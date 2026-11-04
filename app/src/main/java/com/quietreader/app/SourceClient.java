package com.quietreader.app;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.Elements;

/**
 * Fetches and parses pages for one {@link BookSource}.
 *
 * <p>Every public method blocks on network or disk and must be called from a background thread; the
 * class does no thread management of its own. Results come back as plain data
 * ({@link SearchResult}, {@link Chapter}, {@code String}) so the UI layer never has to touch HTML.</p>
 *
 * <h3>Network boundaries</h3>
 * <ul>
 *   <li>HTTPS only, on every hop of a redirect chain (at most {@value #MAX_REDIRECTS} hops) and a
 *       redirect that points back at an address already visited is refused. An {@code http://} link
 *       is refused, never upgraded silently.</li>
 *   <li>Connect / read timeouts, one automatic retry for connection errors and 5xx / 429, and a
 *       total wall-clock budget ({@value #TOTAL_TIMEOUT_MS} ms) for one public call so a slowly
 *       trickling response cannot hold a task forever.</li>
 *   <li>Response size caps; a declared {@code Content-Length} over the cap aborts before reading.</li>
 *   <li>Charset: a BOM, then an explicit source charset such as GBK, then the
 *       {@code Content-Type} header, a {@code <meta charset>} sniff, and finally the UTF-8 /
 *       GB18030 fallback used by {@link TxtBook}.</li>
 *   <li>WebView login cookies are bridged through Android {@code CookieManager}. Cookies are sent
 *       to HTTPS requests and response cookies are retained across redirects without being logged.</li>
 *   <li>The latest request exposes a sanitised original/final URL trace, HTTP statuses, raw
 *       {@code Location} headers, and whether a hop came from the website or application URL
 *       resolution. Credentials are removed before a trace can be displayed.</li>
 *   <li>Connections and streams are always closed / disconnected.</li>
 * </ul>
 *
 * <h3>取消（cancellation）</h3>
 * <p>A client can be cancelled either by interrupting the thread that is inside one of the network
 * methods, or by calling {@link #cancel()} from any thread. Both are checked while reading bytes,
 * between redirect hops, before a retry, and between two sources in
 * {@link #searchAll(List, String, List)}; a cancelled request fails with
 * {@link CancelledException} instead of being reported as an ordinary source failure, so the caller
 * can tell "user left the screen" apart from "this site is broken". Cancellation is sticky for the
 * lifetime of the instance: once {@link #cancel()} has been called every later network call on the
 * same instance throws immediately, and a new {@code SourceClient} is needed to fetch again.
 * Disk-only helpers ({@link #clearCache()}, {@link #cacheSizeBytes()}, …) keep working.</p>
 *
 * <h3>Cache</h3>
 * Chapter bodies and tables of contents live under {@code filesDir/source_cache/<layout version>}.
 * File names are SHA-256 hashes of the source id, a fingerprint of the source's rules and the URL —
 * never book titles or raw URLs. Because the fingerprint is part of the key, editing a rule (or
 * importing an updated definition with the same id / URL) never serves text fetched with the old
 * rules; the layout version in the path keeps caches written by older client versions from being
 * read back at all. Reads are offline-first: a cached chapter is returned without touching the
 * network unless {@code refresh} is true, which is what 追更 uses to bypass the cache.</p>
 *
 * <h3>Not supported</h3>
 * No JavaScript execution in fetched book pages, no form POST, no multi-page chapters, and no rule
 * language beyond {@code selector@attr}. Authentication uses a separate WebView login screen whose
 * cookies this client can read.
 */
public final class SourceClient {
    /** Cap on one search page worth of hits. */
    public static final int MAX_SEARCH_RESULTS = 60;
    /** Cap on one table of contents; further rows are dropped. */
    public static final int MAX_CHAPTERS = 3000;
    /** Cap on one normalised chapter body, in characters. */
    public static final int MAX_CONTENT_CHARS = 300_000;
    /** A body shorter than this is treated as a rule failure rather than a chapter. */
    public static final int MIN_CONTENT_CHARS = 20;
    /**
     * Upper bound for one cached table of contents, in bytes. The very same limit is applied when
     * reading and when writing, so a directory that was written can always be read back: a full
     * {@value #MAX_CHAPTERS} rows of long titles and URLs stay far below it. A directory that would
     * not fit is simply not cached (see {@code writeTocCache}).
     */
    public static final int TOC_CACHE_MAX_BYTES = 4 * 1024 * 1024;

    private static final int MAX_HTML_BYTES = 4 * 1024 * 1024;
    private static final int MAX_SOURCE_JSON_BYTES = 256 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 20_000;
    /** Wall-clock budget for one public call, all hops, retries and reads included. */
    private static final long TOTAL_TIMEOUT_MS = 60_000L;
    private static final int MAX_REDIRECTS = 5;
    private static final int RETRY_DELAY_MS = 300;
    /** One chapter body is at most {@link #MAX_CONTENT_CHARS} chars, i.e. ≤ 4 UTF-8 bytes each. */
    private static final int MAX_CHAPTER_CACHE_BYTES = MAX_CONTENT_CHARS * 4;
    /** Bumped whenever the cache layout or the cache key changes; older trees are never read. */
    private static final String CACHE_LAYOUT_VERSION = "v2";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) QuietReader/1.0";

    private static final Pattern NOISE_LINE = Pattern.compile(
            "^(上一[章页]|下一[章页]|返回目录|目\\s*录|加入书签|投推荐票|章节错误.*|本章未完.*"
                    + "|请记住本站.*|手机用户请浏览.*|.*最新章节.*|.*txt下载.*)$",
            Pattern.CASE_INSENSITIVE);
    /** A blank line inside one text node still marks a paragraph break. */
    private static final Pattern BLANK_LINE = Pattern.compile("\\r?\\n[ \\t\\u00A0]*\\r?\\n");

    /** Elements dropped with their whole subtree: they never carry chapter text. */
    private static final Set<String> SKIPPED_TAGS = Set.of(
            "script", "style", "noscript", "template", "iframe", "frame", "frameset",
            "object", "embed", "applet", "svg", "canvas", "audio", "video", "map", "area",
            "form", "input", "select", "option", "optgroup", "button", "textarea", "label",
            "nav", "aside", "menu", "dialog", "link", "meta", "base", "head", "title");

    /** Tags that start a new line when content is normalised into plain text. */
    private static final Set<String> BLOCK_TAGS = Set.of(
            "p", "div", "section", "article", "main", "header", "footer", "address",
            "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "figure", "figcaption",
            "ul", "ol", "li", "dl", "dt", "dd", "table", "caption", "thead", "tbody", "tfoot",
            "tr", "td", "th", "hr", "center", "details", "summary", "fieldset", "body", "html");

    private final File cacheBase;
    private final File chapterRoot;
    private final File tocRoot;
    private final Object cancelLock = new Object();
    /** Every connection currently in flight, so {@link #cancel()} can break blocked reads. */
    private final Set<HttpURLConnection> inFlight =
            Collections.newSetFromMap(new IdentityHashMap<HttpURLConnection, Boolean>());
    /** Rule fingerprints by source instance; recomputing them per chapter would be wasteful. */
    private final Map<BookSource, String> fingerprints =
            Collections.synchronizedMap(new WeakHashMap<BookSource, String>());
    private final NetworkCookieBridge cookies = NetworkCookieBridge.create();
    private volatile NetworkDiagnostics.Trace lastNetworkTrace;
    private volatile boolean cancelled;

    public SourceClient(Context context) {
        Context app = context == null ? null : context.getApplicationContext();
        Context base = app == null ? context : app;
        if (base == null) throw new IllegalArgumentException("SourceClient 需要 Context");
        this.cacheBase = new File(base.getFilesDir(), "source_cache");
        File versioned = new File(cacheBase, CACHE_LAYOUT_VERSION);
        this.chapterRoot = new File(versioned, "chapters");
        this.tocRoot = new File(versioned, "toc");
    }

    // --------------------------------------------------------------- lifecycle

    /**
     * Cancels this client: every request in flight (including one blocked inside a socket read) is
     * disconnected, and every later network call on this instance throws {@link CancelledException}
     * instead of touching the network.
     *
     * <p>Safe to call from any thread, more than once, and while several requests are in flight on
     * different threads — the in-flight connections are tracked per connection, so cancellation
     * affects exactly the requests of this instance and never the connections of another
     * {@code SourceClient}.</p>
     *
     * <p>Cancellation is one-way: it is not cleared by a later call. Background work that has to
     * continue after a cancel (for example a re-query when the user comes back) must use a fresh
     * {@code SourceClient}. The caller is responsible for not storing results that arrive after
     * cancellation; once a method throws {@link CancelledException} it never returns a value.</p>
     */
    public void cancel() {
        List<HttpURLConnection> open;
        synchronized (cancelLock) {
            cancelled = true;
            open = new ArrayList<>(inFlight);
        }
        for (HttpURLConnection connection : open) {
            try {
                connection.disconnect();
            } catch (RuntimeException ignored) {
                // Disconnecting an already closed connection is harmless.
            }
        }
    }

    /** True once {@link #cancel()} has been called; the client then refuses every new request. */
    public boolean isCancelled() {
        return cancelled;
    }

    /**
     * Latest request trace as one safe line, including every website redirect and the final URL.
     * Empty before the first request. Cookie and authorization headers are never included.
     */
    public String lastNetworkTrace() {
        NetworkDiagnostics.Trace trace = lastNetworkTrace;
        return trace == null ? "" : trace.describe();
    }

    // ------------------------------------------------------------------ search

    /**
     * Runs one search on one source.
     *
     * @return hits in page order, deduplicated by detail URL, at most {@value #MAX_SEARCH_RESULTS}
     * @throws SourceRuleException when the source is disabled, the list selector matches nothing, or
     *     no row yields both a title and an HTTPS detail link
     * @throws CancelledException when {@link #cancel()} was called or the calling thread was
     *     interrupted while the request was running; the interrupt flag is left set
     * @throws IOException on network / HTTP failure, or when the total request budget runs out
     */
    public List<SearchResult> search(BookSource source, String query) throws IOException, SourceRuleException {
        Deadline deadline = new Deadline();
        checkCancelled(deadline);
        requireUsable(source);
        String searchUrl = searchUrlOf(source, query);
        Page page = fetch(searchUrl, MAX_HTML_BYTES, deadline, configuredCharsetOf(source));
        Document document = Jsoup.parse(page.body, page.url);
        checkCancelled(deadline);

        listSelector(source.search.list, "搜索列表选择器 search.list");
        Elements rows = source.search.list.select(document);
        if (rows.isEmpty()) {
            throw new SourceRuleException("搜索列表选择器没有匹配到任何条目（站点结构可能已变化）："
                    + source.search.list.raw());
        }
        Map<String, SearchResult> unique = new LinkedHashMap<>();
        for (Element row : rows) {
            String title = source.search.title.apply(row, page.url);
            String detailUrl = source.search.detailUrl.apply(row, page.url);
            recordRuleResolution(source.search.detailUrl, row, page.url, detailUrl);
            if (title.isEmpty() || detailUrl.isEmpty() || !isHttps(detailUrl)) continue;
            String author = source.search.author.apply(row, page.url);
            String cover = source.search.cover.apply(row, page.url);
            if (!cover.isEmpty() && !isHttps(cover)) cover = "";
            if (unique.containsKey(detailUrl)) continue;
            unique.put(detailUrl, new SearchResult(source.id, title, author, detailUrl, cover));
            if (unique.size() >= MAX_SEARCH_RESULTS) break;
        }
        if (unique.isEmpty()) {
            throw new SourceRuleException("搜索命中 " + rows.size() + " 行，但都缺少标题或 HTTPS 详情链接，"
                    + "请检查搜索标题与详情链接规则");
        }
        return new ArrayList<>(unique.values());
    }

    /**
     * Searches several sources and merges the hits. A broken source is reported through
     * {@code failures} while the other sources still return their results.
     *
     * <p>Cancellation is not a source failure: when {@link #cancel()} was called, or when the calling
     * thread is interrupted, the loop stops before the next source (an ongoing request throws and is
     * caught here), no {@link SourceFailure} entry is added for it, and the hits collected so far are
     * returned. A caller that treats an empty / short list as "still searching" must therefore also
     * check {@link #isCancelled()} or the interrupt flag.</p>
     *
     * @param failures optional out-parameter that receives one entry per failing source; may be null
     */
    public List<SearchResult> searchAll(List<BookSource> sources, String query, List<SourceFailure> failures) {
        List<SearchResult> merged = new ArrayList<>();
        if (sources == null) return merged;
        Map<String, SearchResult> seen = new LinkedHashMap<>();
        for (BookSource source : sources) {
            if (cancelled || Thread.currentThread().isInterrupted()) break;
            if (source == null || !source.enabled) continue;
            try {
                for (SearchResult result : search(source, query)) {
                    String key = result.sourceId + "\n" + result.detailUrl;
                    if (seen.containsKey(key)) continue;
                    seen.put(key, result);
                    merged.add(result);
                }
            } catch (CancelledException cancelledRequest) {
                // 取消不是“这个书源失败”：立刻停下，不写 failures，也不继续下一个书源。
                break;
            } catch (SourceRuleException rule) {
                addFailure(failures, new SourceFailure(source.id, source.name, rule.getMessage(), true));
            } catch (IOException network) {
                addFailure(failures, new SourceFailure(source.id, source.name, messageOf(network), false));
            } catch (RuntimeException unexpected) {
                addFailure(failures, new SourceFailure(source.id, source.name,
                        "书源执行失败：" + messageOf(unexpected), false));
            }
        }
        return merged;
    }

    // ---------------------------------------------------------------- chapters

    /** Table of contents, served from the cache when present. */
    public List<Chapter> chapters(BookSource source, SearchResult result) throws IOException, SourceRuleException {
        return chapters(source, result, false);
    }

    /**
     * Table of contents.
     *
     * @param refresh true to ignore the cached copy and re-read the site (目录刷新 / 追更)
     * @throws SourceRuleException when the detail page or the toc rules do not produce any usable
     *     HTTPS chapter link
     * @throws CancelledException when {@link #cancel()} was called or the thread was interrupted;
     *     a cached directory is still returned, because no request was needed for it
     * @throws IOException on network / HTTP failure, or when the total request budget runs out
     */
    public List<Chapter> chapters(BookSource source, SearchResult result, boolean refresh)
            throws IOException, SourceRuleException {
        Deadline deadline = new Deadline();
        checkCancelled(deadline);
        requireUsable(source);
        if (result == null || result.detailUrl == null || result.detailUrl.trim().isEmpty()) {
            throw new SourceRuleException("缺少详情页地址，无法读取目录");
        }
        String detailUrl = result.detailUrl.trim();
        BookSource.requireHttps(detailUrl, "详情页地址");

        File cacheFile = tocFile(source, detailUrl);
        if (!refresh) {
            List<Chapter> cached = readTocCache(cacheFile);
            if (cached != null && !cached.isEmpty()) return cached;
        }

        String configuredCharset = configuredCharsetOf(source);
        Page detailPage = fetch(detailUrl, MAX_HTML_BYTES, deadline, configuredCharset);
        Document detailDocument = Jsoup.parse(detailPage.body, detailPage.url);
        Page tocPage = detailPage;
        Document tocDocument = detailDocument;

        String tocUrl = source.detail.tocUrl.apply(detailDocument, detailPage.url);
        recordRuleResolution(source.detail.tocUrl, detailDocument, detailPage.url, tocUrl);
        if (!tocUrl.isEmpty() && !tocUrl.equals(detailPage.url)) {
            if (!isHttps(tocUrl)) throw new SourceRuleException("目录页链接不是 HTTPS，已拒绝访问");
            tocPage = fetch(tocUrl, MAX_HTML_BYTES, deadline, configuredCharset);
            tocDocument = Jsoup.parse(tocPage.body, tocPage.url);
        }
        checkCancelled(deadline);

        listSelector(source.toc.list, "目录列表选择器 toc.list");
        Elements rows = source.toc.list.select(tocDocument);
        if (rows.isEmpty()) {
            throw new SourceRuleException("目录列表选择器没有匹配到任何条目（站点结构可能已变化）："
                    + source.toc.list.raw());
        }
        Map<String, Chapter> unique = new LinkedHashMap<>();
        for (Element row : rows) {
            String title = source.toc.title.apply(row, tocPage.url);
            String url = source.toc.url.apply(row, tocPage.url);
            recordRuleResolution(source.toc.url, row, tocPage.url, url);
            if (title.isEmpty() || url.isEmpty() || !isHttps(url)) continue;
            if (unique.containsKey(url)) continue;
            unique.put(url, new Chapter(title, url));
            if (unique.size() >= MAX_CHAPTERS) break;
        }
        if (unique.isEmpty()) {
            throw new SourceRuleException("目录命中 " + rows.size() + " 行，但没有可用的标题与 HTTPS 章节链接，"
                    + "请检查目录标题与链接规则");
        }
        List<Chapter> chapters = new ArrayList<>(unique.values());
        writeTocCache(cacheFile, tocPage.url, chapters);
        return chapters;
    }

    // ---------------------------------------------------------------- reading

    /** Chapter body, preferring the on-disk cache. */
    public String readChapter(BookSource source, Chapter chapter) throws IOException, SourceRuleException {
        return readChapter(source, chapter, false);
    }

    /**
     * Chapter body as plain text, one paragraph per line.
     *
     * @param refresh true to ignore the cached copy (追更 / 重新抓取)
     * @throws SourceRuleException when the chapter URL is not HTTPS, the content selector matches
     *     nothing, the result looks like navigation, or the text is too short / too long
     * @throws CancelledException when {@link #cancel()} was called or the thread was interrupted;
     *     a cached body is still returned, because no request was needed for it
     * @throws IOException on network / HTTP failure, or when the total request budget runs out
     */
    public String readChapter(BookSource source, Chapter chapter, boolean refresh)
            throws IOException, SourceRuleException {
        Deadline deadline = new Deadline();
        checkCancelled(deadline);
        requireUsable(source);
        if (chapter == null || chapter.url == null || chapter.url.trim().isEmpty()) {
            throw new SourceRuleException("缺少章节地址，无法读取正文");
        }
        String url = chapter.url.trim();
        BookSource.requireHttps(url, "章节地址");

        File cacheFile = chapterFile(source, url);
        if (!refresh) {
            String cached = readCachedChapter(cacheFile);
            if (cached != null) return cached;
        }

        Page page = fetch(url, MAX_HTML_BYTES, deadline, configuredCharsetOf(source));
        Document document = Jsoup.parse(page.body, page.url);
        String text = extractContent(source, document);
        writeCachedChapter(cacheFile, text);
        return text;
    }

    /** True when a chapter body is already on disk; lets the UI skip the "正在下载" state. */
    public boolean hasCachedChapter(BookSource source, Chapter chapter) {
        if (source == null || chapter == null || chapter.url == null) return false;
        return chapterFile(source, chapter.url.trim()).isFile();
    }

    // ------------------------------------------------------------------- cache

    /** Deletes every cached chapter body and table of contents, including older layout versions. */
    public void clearCache() {
        deleteChildren(cacheBase);
    }

    /** Deletes the cached data of one source (both chapter bodies and directories). */
    public void clearCache(String sourceId) {
        if (sourceId == null || sourceId.isEmpty()) return;
        String dirName = BookSource.sha256Hex(sourceId).substring(0, 16);
        File[] versions = cacheBase.listFiles();
        if (versions == null) return;
        for (File version : versions) {
            deleteRecursively(new File(new File(version, "chapters"), dirName));
            deleteRecursively(new File(new File(version, "toc"), dirName));
        }
    }

    /** Total size of the cache in bytes, for a "已缓存 X KB" label. */
    public long cacheSizeBytes() {
        return sizeOf(cacheBase);
    }

    // ------------------------------------------------------------- source JSON

    /**
     * Downloads a source definition (link import). The caller then passes the returned text to
     * {@link SourceRepository#importJson(String)}; this method never imports anything by itself.
     *
     * @throws IOException on network failure or when the payload exceeds {@value #MAX_SOURCE_JSON_BYTES}
     * @throws SourceRuleException when the URL is not HTTPS
     * @throws CancelledException when {@link #cancel()} was called or the thread was interrupted
     */
    public String fetchSourceJson(String url) throws IOException, SourceRuleException {
        Deadline deadline = new Deadline();
        checkCancelled(deadline);
        BookSource.requireHttps(url == null ? "" : url.trim(), "书源链接");
        Page page = fetch(url.trim(), MAX_SOURCE_JSON_BYTES, deadline, "");
        return page.body;
    }

    // ----------------------------------------------------------------- parsing

    /**
     * Pulls the body out of the configured container and normalises it into paragraphs. A selector
     * that matched a whole layout usually yields text dominated by links; that is reported instead of
     * being stored as a chapter.
     */
    private String extractContent(BookSource source, Document document) throws SourceRuleException {
        return extractContentText(source.content.text, document);
    }

    /**
     * Body extraction for a configured rule: native CSS rules behave exactly like
     * {@link #extractContentText(String, Document)}, Legado default rules select the containers
     * through the compiled chain and then share the same paragraph cleaning and limits.
     */
    static String extractContentText(BookSource.Rule rule, Document document) throws SourceRuleException {
        String selector = listSelector(rule, "正文选择器 content.text");
        if (rule.chain == null) return extractContentText(selector, document);
        if (document == null) {
            throw new SourceRuleException("正文选择器没有匹配到内容（站点结构可能已变化）：" + selector);
        }
        return extractMatchedText(rule.select(document), selector);
    }

    /**
     * Core of {@link #extractContent(BookSource, Document)}, package-visible so it can be unit-tested
     * with a locally built jsoup document (no Context, no network).
     *
     * <p>The text is collected in DOM order instead of "either all {@code <p>} or
     * {@code wholeText()}": every bit of text is visited exactly once, so a container that mixes
     * direct text, inline elements, {@code <div>}s and {@code <p>}s keeps all of it without
     * duplication. Block-level elements and {@code <br>} end a line, so a {@code <br>} inside a
     * {@code <p>} still produces two paragraphs. Elements that never carry chapter text
     * ({@code script}, {@code style}, {@code nav}, forms, media, …) are dropped with their subtree.
     * When the selector matches several elements that nest inside each other, only the outermost ones
     * are used, again to avoid counting the same text twice.</p>
     *
     * @throws SourceRuleException when the selector is invalid, matched nothing, matched only
     *     navigation, or produced too little / too much text
     */
    static String extractContentText(String selector, Document document) throws SourceRuleException {
        if (document == null) {
            throw new SourceRuleException("正文选择器没有匹配到内容（站点结构可能已变化）：" + selector);
        }
        Elements matched;
        try {
            matched = document.select(selector);
        } catch (RuntimeException invalid) {
            throw new SourceRuleException("正文选择器不是有效的 CSS 选择器：" + selector);
        }
        return extractMatchedText(matched, selector);
    }

    /** Shared body cleaning for native CSS and Legado default rules; {@code selector} is for messages only. */
    private static String extractMatchedText(Elements matched, String selector) throws SourceRuleException {
        if (matched.isEmpty()) {
            throw new SourceRuleException("正文选择器没有匹配到内容（站点结构可能已变化）：" + selector);
        }

        List<String> lines = new ArrayList<>();
        int linkCount = 0;
        for (Element box : outermost(matched)) {
            linkCount += box.select("a").size();
            TextLines sink = new TextLines();
            for (Node child : box.childNodes()) collect(child, sink, false);
            sink.flush();
            lines.addAll(sink.lines);
        }

        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            if (text.length() > 0) text.append('\n');
            text.append(line);
            if (text.length() > MAX_CONTENT_CHARS) {
                throw new SourceRuleException("章节内容超过上限 " + MAX_CONTENT_CHARS + " 字，已拒绝保存");
            }
        }
        String body = text.toString();
        if (linkCount >= 8 && body.length() < linkCount * 12) {
            throw new SourceRuleException("正文选择器匹配到的内容更像目录或导航（" + linkCount
                    + " 个链接），请把正文规则指向正文容器");
        }
        if (body.length() < MIN_CONTENT_CHARS) {
            throw new SourceRuleException("正文内容为空或过短（" + body.length() + " 字），请检查正文选择器");
        }
        return body;
    }

    /** Drops elements whose ancestor also matched, so nested matches are never counted twice. */
    private static List<Element> outermost(Elements matched) {
        Set<Element> all = Collections.newSetFromMap(new IdentityHashMap<Element, Boolean>());
        all.addAll(matched);
        List<Element> roots = new ArrayList<>();
        for (Element element : matched) {
            boolean nested = false;
            for (Element parent : element.parents()) {
                if (all.contains(parent)) {
                    nested = true;
                    break;
                }
            }
            if (!nested) roots.add(element);
        }
        return roots;
    }

    /** Walks one node in document order, letting {@link TextLines} decide where a line ends. */
    private static void collect(Node node, TextLines sink, boolean preformatted) {
        if (node instanceof TextNode) {
            sink.addText(((TextNode) node).getWholeText(), preformatted);
            return;
        }
        if (!(node instanceof Element)) return; // comments and data nodes hold no readable text
        Element element = (Element) node;
        String tag = element.normalName();
        if (SKIPPED_TAGS.contains(tag)) return;
        if ("br".equals(tag)) {
            sink.breakLine();
            return;
        }
        boolean block = BLOCK_TAGS.contains(tag);
        if (block) sink.breakLine();
        boolean childPreformatted = preformatted || "pre".equals(tag);
        for (Node child : element.childNodes()) collect(child, sink, childPreformatted);
        if (block) sink.breakLine();
    }

    /**
     * Accumulates readable text into whole lines. Whitespace collapses to a single space (as a
     * browser renders it), a blank line inside a text node and any newline inside {@code <pre>} end a
     * line, and the site's own navigation lines are dropped.
     */
    private static final class TextLines {
        final List<String> lines = new ArrayList<>();
        private final StringBuilder current = new StringBuilder();
        private boolean pendingSpace;

        void addText(String raw, boolean preformatted) {
            if (raw == null || raw.isEmpty()) return;
            if (preformatted) {
                int start = 0;
                for (int i = 0; i < raw.length(); i++) {
                    if (raw.charAt(i) == '\n') {
                        appendInline(raw.substring(start, i));
                        breakLine();
                        start = i + 1;
                    }
                }
                appendInline(raw.substring(start));
                return;
            }
            Matcher blank = BLANK_LINE.matcher(raw);
            int start = 0;
            while (blank.find()) {
                appendInline(raw.substring(start, blank.start()));
                breakLine();
                start = blank.end();
            }
            appendInline(raw.substring(start));
        }

        void breakLine() {
            flush();
        }

        void flush() {
            String line = BookSource.cleanText(current.toString());
            current.setLength(0);
            pendingSpace = false;
            if (line.isEmpty()) return;
            if (line.length() <= 40 && NOISE_LINE.matcher(line).matches()) return;
            lines.add(line);
        }

        private void appendInline(String raw) {
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c == '\u200B' || c == '\uFEFF') continue;
                if (c == '\u00A0' || Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                    pendingSpace = true;
                    continue;
                }
                if (pendingSpace && current.length() > 0) current.append(' ');
                pendingSpace = false;
                current.append(c);
            }
        }
    }

    // -------------------------------------------------------------------- HTTP

    private Page fetch(String url, int maxBytes, Deadline deadline, String configuredCharset)
            throws IOException, SourceRuleException {
        IOException failure = null;
        // One builder for every attempt so the published trace keeps the first attempt's chain.
        NetworkDiagnostics.Builder trace = NetworkDiagnostics.Trace.builder(url);
        for (int attempt = 0; attempt < 2; attempt++) {
            checkCancelled(deadline);
            if (attempt > 0) trace.retry(attempt + 1, failure == null ? "" : messageOf(failure));
            try {
                return fetchOnce(url, maxBytes, deadline, configuredCharset, trace);
            } catch (CancelledException stop) {
                throw stop;
            } catch (HttpStatusException status) {
                if (!status.retryable() || attempt == 1) throw status;
                failure = status;
            } catch (IOException network) {
                if (cancelled || Thread.currentThread().isInterrupted()) {
                    // disconnect() from cancel() shows up here as an ordinary socket error.
                    throw new CancelledException("请求已取消");
                }
                if (attempt == 1) throw network;
                failure = network;
            }
            pauseBeforeRetry(deadline);
        }
        throw failure == null ? new IOException("网络请求失败") : failure;
    }

    private Page fetchOnce(String url, int maxBytes, Deadline deadline, String configuredCharset,
                           NetworkDiagnostics.Builder trace)
            throws IOException, SourceRuleException {
        String current = url;
        Set<String> visited = new LinkedHashSet<>();
        visited.add(current);
        int finalStatus = 0;
        boolean traceRecorded = false;
        try {
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                checkCancelled(deadline);
                URL target;
                try {
                    target = new URL(current);
                } catch (MalformedURLException bad) {
                    String message = "地址格式不正确，无法访问：" + NetworkDiagnostics.safeUrl(current);
                    publishTrace(trace.finish(current, finalStatus, message));
                    traceRecorded = true;
                    throw new IOException(message);
                }
                if (!"https".equalsIgnoreCase(target.getProtocol())) {
                    String message = "仅允许访问 HTTPS 地址，已拒绝 "
                            + target.getProtocol() + ":// 链接：" + NetworkDiagnostics.safeUrl(current);
                    publishTrace(trace.finish(current, finalStatus, message));
                    traceRecorded = true;
                    throw new SourceRuleException(message);
                }
                HttpURLConnection connection = null;
                boolean registered = false;
                try {
                    connection = (HttpURLConnection) target.openConnection();
                    int remaining = deadline.remainingMillis();
                    connection.setConnectTimeout(Math.min(CONNECT_TIMEOUT_MS, remaining));
                    connection.setReadTimeout(Math.min(READ_TIMEOUT_MS, remaining));
                    connection.setInstanceFollowRedirects(false);
                    connection.setUseCaches(false);
                    connection.setRequestProperty("User-Agent", USER_AGENT);
                    connection.setRequestProperty("Accept",
                            "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.5");
                    connection.setRequestProperty("Accept-Encoding", "identity");
                    connection.setRequestProperty("Connection", "close");
                    String cookieHeader = cookies.headerFor(current);
                    if (!cookieHeader.isEmpty()) connection.setRequestProperty("Cookie", cookieHeader);
                    synchronized (cancelLock) {
                        if (cancelled) throw new CancelledException("请求已取消");
                        inFlight.add(connection);
                        registered = true;
                    }

                    int code = connection.getResponseCode();
                    finalStatus = code;
                    cookies.storeResponseCookies(current, connection.getHeaderFields());
                    if (code >= 300 && code < 400) {
                        String location = connection.getHeaderField("Location");
                        if (location == null || location.trim().isEmpty()) {
                            String message = "服务器返回 " + code + " 重定向但缺少 Location 头";
                            publishTrace(trace.finish(current, code, message));
                            traceRecorded = true;
                            throw new IOException(message);
                        }
                        String next = BookSource.resolveUrl(current, location.trim());
                        trace.websiteRedirect(current, code, location.trim(), next);
                        if (!isHttps(next)) {
                            String message = "网站将 HTTPS 请求重定向到非 HTTPS 地址，"
                                    + "为保护账号与内容未自动升级或继续访问。"
                                    + " 原地址：" + NetworkDiagnostics.safeUrl(current)
                                    + "；HTTP " + code + " Location："
                                    + NetworkDiagnostics.safeUrl(location.trim())
                                    + "；解析后：" + NetworkDiagnostics.safeUrl(next);
                            publishTrace(trace.finish(next, code, message));
                            traceRecorded = true;
                            throw new SourceRuleException(message);
                        }
                        if (!visited.add(next)) {
                            String message = "重定向出现循环（" + NetworkDiagnostics.safeUrl(next)
                                    + "），已停止";
                            publishTrace(trace.finish(next, code, message));
                            traceRecorded = true;
                            throw new IOException(message);
                        }
                        current = next;
                        continue;
                    }
                    if (code < 200 || code >= 300) {
                        trace.httpStatus(current, code);
                        HttpStatusException status = new HttpStatusException(code,
                                "网站返回 HTTP " + code + "：" + NetworkDiagnostics.safeUrl(current));
                        publishTrace(trace.finish(current, code, status.getMessage()));
                        traceRecorded = true;
                        throw status;
                    }
                    long declared = connection.getContentLengthLong();
                    if (declared > maxBytes) {
                        String message = "响应内容过大（" + declared + " 字节，上限 "
                                + maxBytes + " 字节）";
                        publishTrace(trace.finish(current, code, message));
                        traceRecorded = true;
                        throw new IOException(message);
                    }
                    InputStream stream = connection.getInputStream();
                    String encoding = connection.getContentEncoding();
                    if (encoding != null && encoding.toLowerCase(Locale.ROOT).contains("gzip")) {
                        stream = new GZIPInputStream(stream);
                    }
                    byte[] body;
                    try {
                        body = readLimited(stream, maxBytes, deadline);
                    } finally {
                        closeQuietly(stream);
                    }
                    String decoded = NetworkDiagnostics.decodeResponse(
                            body, connection.getContentType(), configuredCharset);
                    publishTrace(trace.finish(current, code, ""));
                    traceRecorded = true;
                    return new Page(current, decoded);
                } finally {
                    if (registered) {
                        synchronized (cancelLock) {
                            inFlight.remove(connection);
                        }
                    }
                    if (connection != null) connection.disconnect();
                }
            }
            String message = "重定向次数超过 " + MAX_REDIRECTS + " 次，已停止";
            publishTrace(trace.finish(current, finalStatus, message));
            traceRecorded = true;
            throw new IOException(message);
        } catch (SourceRuleException | IOException failure) {
            if (!traceRecorded) {
                publishTrace(trace.finish(current, finalStatus, messageOf(failure)));
            }
            throw failure;
        }
    }

    private byte[] readLimited(InputStream input, int maxBytes, Deadline deadline) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(16_384);
        byte[] buffer = new byte[16_384];
        int total = 0;
        int count;
        while (true) {
            // Checked on every chunk: a server trickling one byte at a time keeps resetting the
            // socket read timeout, so only a total budget (plus interrupt / cancel) stops it.
            checkCancelled(deadline);
            count = input.read(buffer);
            if (count == -1) break;
            total += count;
            if (total > maxBytes) throw new IOException("响应内容超过上限 " + maxBytes + " 字节，已中止下载");
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private void recordRuleResolution(BookSource.Rule rule, Element context, String page, String resolved) {
        NetworkDiagnostics.Trace trace = lastNetworkTrace;
        if (trace == null || resolved == null || resolved.isEmpty()) return;
        String raw = resolved;
        if (rule.chain != null) {
            for (String value : rule.chain.values(context)) {
                if (!value.trim().isEmpty()) { raw = value.trim(); break; }
            }
        } else {
            Element target = rule.first(context);
            if (target != null && !rule.attr.isEmpty()) {
                raw = target.attr(rule.attr.replace("abs:", "")).trim();
            }
        }
        publishTrace(trace.withAppResolution(page, raw, resolved));
    }

    private void publishTrace(NetworkDiagnostics.Trace trace) {
        lastNetworkTrace = trace;
    }

    private static String configuredCharsetOf(BookSource source) {
        return source == null || source.charset == null ? "" : source.charset;
    }

    /**
     * Applies the coordinated source charset to the search placeholder. With no explicit charset,
     * the existing BookSource.searchUrl path remains the only implementation and stays UTF-8.
     */
    private static String searchUrlOf(BookSource source, String query) throws SourceRuleException {
        String charset = configuredCharsetOf(source);
        String normalized = charset == null ? "" : charset.trim();
        if (normalized.isEmpty() || normalized.equalsIgnoreCase("auto")
                || normalized.equalsIgnoreCase("automatic")) {
            return source.searchUrl(query);
        }
        String keyword = query == null ? "" : query.trim();
        if (keyword.isEmpty()) throw new SourceRuleException("搜索关键词不能为空");
        if (keyword.length() > BookSource.MAX_QUERY_CHARS) {
            throw new SourceRuleException("搜索关键词过长（最多 " + BookSource.MAX_QUERY_CHARS + " 字）");
        }
        String encoded = NetworkDiagnostics.encodeFormComponent(keyword, charset);
        String url = source.searchUrlTemplate.replace(BookSource.QUERY_PLACEHOLDER, encoded);
        BookSource.requireHttps(url, "搜索地址");
        return url;
    }

    private void pauseBeforeRetry(Deadline deadline) throws IOException {
        long pause = Math.min(RETRY_DELAY_MS, deadline.remainingMillis());
        try {
            Thread.sleep(pause);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancelledException("请求已取消");
        }
        checkCancelled(deadline);
    }

    private static void closeQuietly(InputStream stream) {
        if (stream == null) return;
        try {
            stream.close();
        } catch (IOException ignored) {
            // The body was already read or the request is being abandoned; nothing to report.
        }
    }

    /** Fails fast when the request was cancelled, the thread interrupted, or the budget is spent. */
    private void checkCancelled(Deadline deadline) throws IOException {
        if (cancelled) throw new CancelledException("请求已取消");
        if (Thread.currentThread().isInterrupted()) throw new CancelledException("请求已被中断");
        if (deadline != null && deadline.expired()) {
            throw new IOException("请求超时（超过 " + deadline.budgetMs + " 毫秒仍未完成），已中止");
        }
    }

    // ------------------------------------------------------------------ helpers

    private static void requireUsable(BookSource source) throws SourceRuleException {
        if (source == null) throw new SourceRuleException("书源不存在");
        if (!source.enabled) throw new SourceRuleException("书源已停用：" + source.name);
    }

    /** A list/body selector must be a real selector, never "the matched element itself". */
    private static String listSelector(BookSource.Rule rule, String fieldLabel) throws SourceRuleException {
        if (rule == null || rule.selector == null || rule.selector.trim().isEmpty()) {
            throw new SourceRuleException(fieldLabel + "不能为空");
        }
        return rule.selector;
    }

    private static boolean isHttps(String url) {
        if (url == null) return false;
        try {
            URL parsed = new URL(url);
            String host = parsed.getHost();
            return "https".equalsIgnoreCase(parsed.getProtocol()) && host != null && !host.isEmpty();
        } catch (MalformedURLException bad) {
            return false;
        }
    }

    private static String messageOf(Throwable error) {
        String message = error == null ? null : error.getMessage();
        return message == null || message.trim().isEmpty() ? "未知错误" : message.trim();
    }

    private static void addFailure(List<SourceFailure> failures, SourceFailure failure) {
        if (failures != null) failures.add(failure);
    }

    /**
     * Stable fingerprint of everything in a source that changes what is fetched — the rules — with
     * the display name, the stable id and the {@code enabled} flag removed, so renaming a source or
     * switching it off never throws away its cache. Package-visible for unit tests.
     */
    static String ruleFingerprint(BookSource source) {
        if (source == null) return "none";
        JSONObject rules = source.toJson();
        rules.remove("enabled");
        rules.remove("name");
        rules.remove("id");
        return BookSource.sha256Hex(rules.toString()).substring(0, 16);
    }

    private String fingerprintOf(BookSource source) {
        if (source == null) return "none";
        String cached = fingerprints.get(source);
        if (cached != null) return cached;
        String value = ruleFingerprint(source);
        fingerprints.put(source, value);
        return value;
    }

    private File sourceDir(File root, String sourceId) {
        return new File(root, BookSource.sha256Hex(sourceId).substring(0, 16));
    }

    private File chapterFile(BookSource source, String url) {
        String key = source.id + "\n" + fingerprintOf(source) + "\n" + url;
        return new File(sourceDir(chapterRoot, source.id), BookSource.sha256Hex(key) + ".txt");
    }

    private File tocFile(BookSource source, String detailUrl) {
        String key = source.id + "\n" + fingerprintOf(source) + "\n" + detailUrl;
        return new File(sourceDir(tocRoot, source.id), BookSource.sha256Hex(key) + ".json");
    }

    private String readCachedChapter(File file) {
        if (!file.isFile()) return null;
        try {
            String text = new String(readFile(file, MAX_CHAPTER_CACHE_BYTES), StandardCharsets.UTF_8);
            return text.isEmpty() ? null : text;
        } catch (IOException unreadable) {
            return null;
        }
    }

    private void writeCachedChapter(File file, String text) {
        try {
            writeAtomic(file, text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // A cache that cannot be written is not a reading failure.
        }
    }

    private List<Chapter> readTocCache(File file) {
        if (!file.isFile()) return null;
        try {
            // Same limit as the writer: a directory written by writeTocCache is always readable.
            String json = new String(readFile(file, TOC_CACHE_MAX_BYTES), StandardCharsets.UTF_8);
            JSONObject root = new JSONObject(json);
            JSONArray array = root.optJSONArray("chapters");
            if (array == null) return null;
            List<Chapter> chapters = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                String title = item.optString("title", "").trim();
                String url = item.optString("url", "").trim();
                if (title.isEmpty() || url.isEmpty()) continue;
                chapters.add(new Chapter(title, url));
                if (chapters.size() >= MAX_CHAPTERS) break;
            }
            return chapters;
        } catch (IOException | JSONException unreadable) {
            return null;
        }
    }

    private void writeTocCache(File file, String pageUrl, List<Chapter> chapters) {
        try {
            JSONArray array = new JSONArray();
            for (Chapter chapter : chapters) {
                JSONObject item = new JSONObject();
                item.put("title", chapter.title);
                item.put("url", chapter.url);
                array.put(item);
            }
            JSONObject root = new JSONObject();
            root.put("page", pageUrl);
            root.put("fetchedAt", System.currentTimeMillis());
            root.put("chapters", array);
            byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
            if (bytes.length > TOC_CACHE_MAX_BYTES) {
                // Larger than the read limit, so writing it would only produce a file that can never
                // be read back (and a truncated one would be worse). Skip the cache, keep reading.
                return;
            }
            writeAtomic(file, bytes);
        } catch (JSONException | IOException ignored) {
            // Directory caching is an optimisation only.
        }
    }

    private static byte[] readFile(File file, int maxBytes) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream(8192);
            byte[] buffer = new byte[8192];
            int total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > maxBytes) throw new IOException("file too large");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    /**
     * Writes {@code bytes} to {@code target} through a temporary file and an atomic rename. The
     * previous file is never deleted up front: if the move fails the old content stays in place and
     * the temporary file is removed.
     */
    private static void writeAtomic(File target, byte[] bytes) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("无法创建缓存目录 " + parent);
        }
        File temp = new File(parent, target.getName() + ".tmp");
        try (FileOutputStream output = new FileOutputStream(temp, false)) {
            output.write(bytes);
            output.flush();
            output.getFD().sync();
        }
        moveReplacing(temp, target);
    }

    /**
     * Replaces {@code target} with {@code temp} atomically. Uses {@code ATOMIC_MOVE} (a POSIX
     * {@code rename(2)} on Android) with {@code REPLACE_EXISTING}; on any failure the existing target
     * is left untouched and only the temporary file is cleaned up.
     */
    private static void moveReplacing(File temp, File target) throws IOException {
        Path from = temp.toPath();
        Path to = target.toPath();
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            // Still a same-filesystem rename on Android; never deletes the target before the move.
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failed) {
            try {
                Files.deleteIfExists(from);
            } catch (IOException ignored) {
                // The temp file is garbage either way; the target is what matters.
            }
            throw failed;
        }
    }

    private static void deleteChildren(File root) {
        File[] children = root.listFiles();
        if (children == null) return;
        for (File child : children) deleteRecursively(child);
    }

    private static void deleteRecursively(File file) {
        if (file == null) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteRecursively(child);
        }
        file.delete();
    }

    private static long sizeOf(File file) {
        if (file == null || !file.exists()) return 0L;
        if (file.isFile()) return file.length();
        long total = 0L;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) total += sizeOf(child);
        }
        return total;
    }

    /** One request's wall-clock budget, shared by every hop and retry of that request. */
    private static final class Deadline {
        final long budgetMs;
        private final long endAtNanos;

        Deadline() {
            this(TOTAL_TIMEOUT_MS);
        }

        Deadline(long budgetMs) {
            this.budgetMs = budgetMs;
            this.endAtNanos = System.nanoTime() + budgetMs * 1_000_000L;
        }

        boolean expired() {
            return System.nanoTime() - endAtNanos >= 0;
        }

        int remainingMillis() {
            long left = (endAtNanos - System.nanoTime()) / 1_000_000L;
            if (left < 1L) return 1;
            return (int) Math.min(Integer.MAX_VALUE, left);
        }
    }

    /** One fetched page: final (post-redirect) URL plus decoded body. */
    private static final class Page {
        final String url;
        final String body;

        Page(String url, String body) {
            this.url = url;
            this.body = body;
        }
    }

    /**
     * Thrown when the request was cancelled — either {@link SourceClient#cancel()} was called or the
     * calling thread was interrupted. Deliberately a subtype of {@link IOException} so existing
     * callers keep compiling, but distinct so cancellation is never mistaken for a network error or
     * for one broken source among many.
     */
    public static final class CancelledException extends IOException {
        public CancelledException(String message) {
            super(message == null || message.isEmpty() ? "请求已取消" : message);
        }
    }

    /** Non-2xx response; 5xx and 429 are worth one retry, other 4xx are not. */
    private static final class HttpStatusException extends IOException {
        final int code;

        HttpStatusException(int code, String message) {
            super(message);
            this.code = code;
        }

        boolean retryable() {
            return code >= 500 || code == 429;
        }
    }

    // -------------------------------------------------------------- data model

    /** One search hit. All fields are non-null; URLs are absolute HTTPS. */
    public static final class SearchResult {
        /** Id of the {@link BookSource} that produced this hit. */
        public final String sourceId;
        public final String title;
        /** Empty string when the source has no author rule or it matched nothing. */
        public final String author;
        public final String detailUrl;
        /** Empty string when the source has no cover rule; the UI shows a generated cover then. */
        public final String coverUrl;

        /**
         * @param sourceId id of the producing source
         * @param title hit title, already trimmed
         * @param author author text, may be ""
         * @param detailUrl absolute HTTPS detail page URL
         * @param coverUrl absolute HTTPS cover URL, may be ""
         */
        public SearchResult(String sourceId, String title, String author, String detailUrl, String coverUrl) {
            this.sourceId = sourceId == null ? "" : sourceId;
            this.title = title == null ? "" : title;
            this.author = author == null ? "" : author;
            this.detailUrl = detailUrl == null ? "" : detailUrl;
            this.coverUrl = coverUrl == null ? "" : coverUrl;
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof SearchResult)) return false;
            SearchResult that = (SearchResult) other;
            return sourceId.equals(that.sourceId) && detailUrl.equals(that.detailUrl);
        }

        @Override public int hashCode() {
            return 31 * sourceId.hashCode() + detailUrl.hashCode();
        }

        @Override public String toString() {
            return title + (author.isEmpty() ? "" : " · " + author);
        }
    }

    /** One table-of-contents entry. */
    public static final class Chapter {
        public final String title;
        /** Absolute HTTPS chapter page URL; also the cache key. */
        public final String url;

        /**
         * @param title chapter title, already trimmed
         * @param url absolute HTTPS chapter URL
         */
        public Chapter(String title, String url) {
            this.title = title == null ? "" : title;
            this.url = url == null ? "" : url;
        }

        @Override public boolean equals(Object other) {
            return other instanceof Chapter && url.equals(((Chapter) other).url);
        }

        @Override public int hashCode() {
            return url.hashCode();
        }

        @Override public String toString() {
            return title;
        }
    }

    /** One source that failed during {@link #searchAll(List, String, List)}. */
    public static final class SourceFailure {
        public final String sourceId;
        public final String sourceName;
        public final String message;
        /** True when the rules are at fault, false for network / HTTP problems. */
        public final boolean ruleError;

        public SourceFailure(String sourceId, String sourceName, String message, boolean ruleError) {
            this.sourceId = sourceId == null ? "" : sourceId;
            this.sourceName = sourceName == null ? "" : sourceName;
            this.message = message == null ? "书源执行失败" : message;
            this.ruleError = ruleError;
        }

        @Override public String toString() {
            return sourceName + "：" + message;
        }
    }
}
