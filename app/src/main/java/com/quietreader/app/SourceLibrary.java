package com.quietreader.app;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Persistent link between a local shelf book and the web book it came from.
 *
 * <p>The book text itself stays in {@link BookStore}; this class only stores which source and detail
 * page a local {@code bookId} was imported from, plus the list of chapter URLs that are already part
 * of the local text. That list is what makes 追更 possible: a refreshed table of contents minus the
 * imported URLs is exactly the set of new chapters, so an update appends text to the existing book
 * instead of creating a duplicate.</p>
 *
 * <p>All methods are synchronous and touch the disk: call them off the main thread. Writes replace
 * {@code filesDir/sources/library.json} with an atomic move; the old file is never deleted first. An
 * unreadable file is not treated as empty: reads show nothing, writes fail with a message, and the
 * original file stays on disk. Nothing here uses the network and nothing is logged.</p>
 */
public final class SourceLibrary {
    public static final int MAX_BOOKS = 300;

    private static final String FILE_NAME = "library.json";
    private static final String TEMP_NAME = "library.json.tmp";
    private static final int STORE_SCHEMA = 1;
    private static final int MAX_FILE_BYTES = 24 * 1024 * 1024;
    /** Largest journaled text; matches the screen's per-batch limit. */
    static final int MAX_PENDING_CHARS = 5_000_000;

    private final File dir;
    private final File file;
    private Map<Long, NetBook> cache;

    public SourceLibrary(Context context) {
        Context app = context == null ? null : context.getApplicationContext();
        Context base = app == null ? context : app;
        if (base == null) throw new IllegalArgumentException("SourceLibrary 需要 Context");
        this.dir = new File(base.getFilesDir(), "sources");
        this.file = new File(dir, FILE_NAME);
    }

    /** All linked books, most recently updated first. */
    public synchronized List<NetBook> list() {
        List<NetBook> books = new ArrayList<>(load().values());
        Collections.sort(books, (a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        return books;
    }

    /** The link of one local book; null when that book was not imported from a source. */
    public synchronized NetBook get(long bookId) {
        return load().get(bookId);
    }

    /** The linked book for a web book; null when it was never added to the shelf. */
    public synchronized NetBook find(String sourceId, String detailUrl) {
        if (sourceId == null || detailUrl == null) return null;
        for (NetBook book : load().values()) {
            if (book.sourceId.equals(sourceId) && book.detailUrl.equals(detailUrl)) return book;
        }
        return null;
    }

    /**
     * Records (or replaces) the link of a local book, with the chapters already inside its text.
     *
     * @throws SourceRuleException when arguments are unusable, the library is full, or the write fails
     */
    public synchronized NetBook link(long bookId, String sourceId, String detailUrl, String title,
                                     String author, List<SourceClient.Chapter> imported)
            throws SourceRuleException {
        if (bookId <= 0) throw new SourceRuleException("本地书籍编号无效，无法关联书源");
        if (sourceId == null || sourceId.trim().isEmpty()) throw new SourceRuleException("缺少书源编号");
        if (detailUrl == null || detailUrl.trim().isEmpty()) throw new SourceRuleException("缺少详情页地址");
        Map<Long, NetBook> next = new LinkedHashMap<>(loadStrict());
        NetBook old = next.get(bookId);
        if (old != null && old.pending != null) {
            throw new SourceRuleException("这本书有未完成的更新，请先在「追更」页恢复更新");
        }
        if (old == null && next.size() >= MAX_BOOKS) {
            throw new SourceRuleException("网络书数量超过上限 " + MAX_BOOKS + " 本");
        }
        List<SourceClient.Chapter> unique = dedupe(imported);
        NetBook book = new NetBook(bookId, sourceId.trim(), detailUrl.trim(), title, author,
                unique, unique.size(), lastTitleOf(unique), null, System.currentTimeMillis());
        next.put(bookId, book);
        persist(next);
        return book;
    }

    /**
     * Legacy one-step append. Prefer {@link #beginPending} + {@link #commitPending}, which survive a
     * failure between the text append and this record. Chapters already recorded are ignored, and the
     * local count grows only by the chapters really added.
     */
    public synchronized NetBook appendChapters(long bookId, List<SourceClient.Chapter> added)
            throws SourceRuleException {
        Map<Long, NetBook> existing = loadStrict();
        NetBook current = existing.get(bookId);
        if (current == null) throw new SourceRuleException("这本书没有关联书源记录");
        if (current.pending != null) throw new SourceRuleException("这本书有未完成的更新，请先恢复更新");
        List<SourceClient.Chapter> merged = new ArrayList<>(current.chapters);
        Set<String> known = new HashSet<>();
        for (SourceClient.Chapter chapter : merged) known.add(chapter.url);
        List<SourceClient.Chapter> really = new ArrayList<>();
        if (added != null) {
            for (SourceClient.Chapter chapter : added) {
                if (chapter != null && !chapter.url.isEmpty() && known.add(chapter.url)) {
                    merged.add(chapter);
                    really.add(chapter);
                }
            }
        }
        NetBook updated = new NetBook(bookId, current.sourceId, current.detailUrl, current.title,
                current.author, merged, current.localCount + really.size(),
                really.isEmpty() ? current.lastLocalTitle : lastTitleOf(really), null, System.currentTimeMillis());
        Map<Long, NetBook> next = new LinkedHashMap<>(existing);
        next.put(bookId, updated);
        persist(next);
        return updated;
    }

    /**
     * Step 1 of an update: durably stores the exact batch (chapters and the text that will be appended)
     * BEFORE the text is handed to BookStore. If this throws, nothing was appended and nothing changed.
     * The two later steps (append text, {@link #commitPending}) live in different stores and are not
     * atomic together; the journal is what lets a retry replay the same payload.
     */
    public synchronized NetBook beginPending(long bookId, List<SourceClient.Chapter> got, String text)
            throws SourceRuleException {
        Map<Long, NetBook> existing = loadStrict();
        NetBook current = existing.get(bookId);
        if (current == null) throw new SourceRuleException("这本书没有关联书源记录");
        NetBook staged = current.withPending(got, text);
        Map<Long, NetBook> next = new LinkedHashMap<>(existing);
        next.put(bookId, staged);
        persist(next);
        return staged;
    }

    /**
     * Step 3: the pending text is in the book, so record its chapters, add them to the local count and
     * clear the journal. With no pending batch it returns the book unchanged (already committed).
     */
    public synchronized NetBook commitPending(long bookId) throws SourceRuleException {
        Map<Long, NetBook> existing = loadStrict();
        NetBook current = existing.get(bookId);
        if (current == null) throw new SourceRuleException("这本书没有关联书源记录");
        if (current.pending == null) return current;
        Map<Long, NetBook> next = new LinkedHashMap<>(existing);
        NetBook done = current.committed();
        next.put(bookId, done);
        persist(next);
        return done;
    }

    /**
     * Applies a source switch computed by {@link #planSwitch(NetBook, List)}. The recorded chapters
     * become the new source's chapters up to the last title match; the book text is untouched.
     *
     * @throws SourceRuleException when no imported chapter title exists in the new table of contents
     */
    public synchronized NetBook switchSource(long bookId, String newSourceId, String newDetailUrl,
                                             List<SourceClient.Chapter> newToc) throws SourceRuleException {
        Map<Long, NetBook> existing = loadStrict();
        NetBook current = existing.get(bookId);
        if (current == null) throw new SourceRuleException("这本书没有关联书源记录");
        if (newSourceId == null || newSourceId.trim().isEmpty() || newDetailUrl == null
                || newDetailUrl.trim().isEmpty()) {
            throw new SourceRuleException("缺少新书源或详情页地址");
        }
        SwitchPlan plan = planSwitch(current, newToc);
        if (!plan.ok) throw new SourceRuleException(plan.message);
        // Site catalog prefix changes; the count and last title of the text really stored do not.
        NetBook updated = new NetBook(bookId, newSourceId.trim(), newDetailUrl.trim(), current.title,
                current.author, plan.importedAfter, current.localCount, current.lastLocalTitle, null,
                System.currentTimeMillis());
        Map<Long, NetBook> next = new LinkedHashMap<>(existing);
        next.put(bookId, updated);
        persist(next);
        return updated;
    }

    /** Drops the link (call when the local book is deleted). Returns false when none existed. */
    public synchronized boolean remove(long bookId) {
        try {
            Map<Long, NetBook> existing = loadStrict();
            if (!existing.containsKey(bookId)) return false;
            Map<Long, NetBook> next = new LinkedHashMap<>(existing);
            next.remove(bookId);
            persist(next);
            return true;
        } catch (SourceRuleException failed) {
            return false;
        }
    }

    // ------------------------------------------------------------------ pure helpers

    /** Chapters of {@code toc} whose URL is not part of the local book yet, in site order. */
    public static List<SourceClient.Chapter> newChapters(NetBook book, List<SourceClient.Chapter> toc) {
        List<SourceClient.Chapter> fresh = new ArrayList<>();
        if (book == null || toc == null) return fresh;
        Set<String> known = new HashSet<>();
        for (SourceClient.Chapter chapter : book.chapters) known.add(chapter.url);
        for (SourceClient.Chapter chapter : toc) {
            if (chapter != null && !known.contains(chapter.url)) fresh.add(chapter);
        }
        return fresh;
    }

    /**
     * Plans a source switch. The anchor is the LAST chapter really stored in the local text
     * ({@link NetBook#lastLocalTitle}). It must appear exactly once (by normalised title) in
     * {@code newToc}; everything after it is pending. Nothing is guessed: if that last chapter is
     * missing or ambiguous the plan is refused, never silently moved to an earlier chapter, because
     * that would append duplicate content. A book with an unfinished update cannot be switched.
     */
    public static SwitchPlan planSwitch(NetBook book, List<SourceClient.Chapter> newToc) {
        if (book == null || book.localCount <= 0 || book.chapters.isEmpty()) {
            return SwitchPlan.failed("这本书还没有已导入章节，无法按章节名匹配");
        }
        if (book.pending != null) {
            return SwitchPlan.failed("这本书有未完成的更新，请先恢复更新再换源");
        }
        if (newToc == null || newToc.isEmpty()) return SwitchPlan.failed("新书源的目录为空");
        String anchorKey = normalizeTitle(book.lastLocalTitle);
        if (anchorKey.isEmpty()) {
            return SwitchPlan.failed("最后一个已导入章节没有可比较的标题，无法安全换源");
        }
        int anchorIndex = -1;
        int hits = 0;
        for (int i = 0; i < newToc.size(); i++) {
            if (anchorKey.equals(normalizeTitle(newToc.get(i).title))) {
                hits++;
                if (anchorIndex < 0) anchorIndex = i;
            }
        }
        if (hits == 0) {
            return SwitchPlan.failed("新书源的目录里找不到最后一个已导入章节「" + book.lastLocalTitle
                    + "」。为避免追加重复内容，已拒绝换源");
        }
        if (hits > 1) {
            return SwitchPlan.failed("新书源的目录里有 " + hits + " 个章节叫「" + book.lastLocalTitle
                    + "」，无法确定从哪里继续。为避免追加重复内容，已拒绝换源");
        }
        int matched = 0;
        Set<String> newTitles = new HashSet<>();
        for (SourceClient.Chapter chapter : newToc) newTitles.add(normalizeTitle(chapter.title));
        for (SourceClient.Chapter chapter : book.chapters) {
            String key = normalizeTitle(chapter.title);
            if (!key.isEmpty() && newTitles.contains(key)) matched++;
        }
        List<SourceClient.Chapter> after = new ArrayList<>(newToc.subList(0, anchorIndex + 1));
        List<SourceClient.Chapter> pending = new ArrayList<>(newToc.subList(anchorIndex + 1, newToc.size()));
        return new SwitchPlan(true, "", matched, book.chapters.size(), book.lastLocalTitle,
                Collections.unmodifiableList(after), Collections.unmodifiableList(pending));
    }

    /** Title of the last chapter in the list, or "" when it is empty. */
    static String lastTitleOf(List<SourceClient.Chapter> list) {
        return list == null || list.isEmpty() ? "" : list.get(list.size() - 1).title;
    }

    /** Lower-cases and strips whitespace and punctuation so "第1章 开始" equals "第1章开始！". */
    public static String normalizeTitle(String title) {
        if (title == null) return "";
        StringBuilder out = new StringBuilder(title.length());
        for (int i = 0; i < title.length(); i++) {
            char c = title.charAt(i);
            if (Character.isLetterOrDigit(c)) out.append(Character.toLowerCase(c));
        }
        return out.toString().toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------------- storage

    private static List<SourceClient.Chapter> dedupe(List<SourceClient.Chapter> chapters) {
        List<SourceClient.Chapter> out = new ArrayList<>();
        if (chapters == null) return out;
        Set<String> seen = new HashSet<>();
        for (SourceClient.Chapter chapter : chapters) {
            if (chapter != null && !chapter.url.isEmpty() && seen.add(chapter.url)) out.add(chapter);
        }
        return out;
    }

    /**
     * Reading view: an unreadable file shows as empty, but nothing is cached and nothing is written,
     * so the original file stays on disk untouched and is read again on the next call.
     */
    private Map<Long, NetBook> load() {
        try {
            return loadStrict();
        } catch (SourceRuleException unreadable) {
            return Collections.emptyMap();
        }
    }

    /** Writing view: fails instead of pretending an unreadable file is empty (which would overwrite it). */
    private Map<Long, NetBook> loadStrict() throws SourceRuleException {
        if (cache != null) return cache;
        Map<Long, NetBook> loaded = new LinkedHashMap<>();
        if (!file.exists()) {
            cache = loaded;
            return cache;
        }
        try {
            String text = new String(readLimited(file), StandardCharsets.UTF_8);
            JSONArray array = new JSONObject(text).getJSONArray("books");
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                NetBook book = item == null ? null : fromJson(item);
                if (book != null) loaded.put(book.bookId, book);
            }
        } catch (IOException | JSONException unreadable) {
            throw new SourceRuleException("网络书记录文件无法读取，为避免覆盖原记录已停止修改（文件未被改动）", unreadable);
        }
        cache = loaded;
        return cache;
    }

    /** Parses one record. A malformed pending journal throws, so the file reads as unreadable and is never rewritten without it. */
    static NetBook fromJson(JSONObject item) throws JSONException {
        long id = item.optLong("bookId", 0L);
        String sourceId = item.optString("sourceId", "");
        String detailUrl = item.optString("detailUrl", "");
        if (id <= 0 || sourceId.isEmpty() || detailUrl.isEmpty()) return null;
        List<SourceClient.Chapter> chapters = new ArrayList<>();
        JSONArray array = item.optJSONArray("chapters");
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject chapter = array.optJSONObject(i);
                if (chapter == null) continue;
                String url = chapter.optString("url", "");
                if (!url.isEmpty()) chapters.add(new SourceClient.Chapter(chapter.optString("title", ""), url));
            }
        }
        List<SourceClient.Chapter> unique = dedupe(chapters);
        // Records written before localCount existed had exactly the chapters in the text.
        int localCount = item.has("localCount") ? item.getInt("localCount") : unique.size();
        if (localCount < 0) localCount = 0;
        String lastTitle = item.has("lastLocalTitle") ? item.getString("lastLocalTitle") : lastTitleOf(unique);
        PendingUpdate pending = null;
        if (item.has("pending") && !item.isNull("pending")) {
            JSONObject p = item.getJSONObject("pending");
            JSONArray pa = p.getJSONArray("chapters");
            List<SourceClient.Chapter> pc = new ArrayList<>();
            for (int i = 0; i < pa.length(); i++) {
                JSONObject c = pa.getJSONObject(i);
                pc.add(new SourceClient.Chapter(c.getString("title"), c.getString("url")));
            }
            pending = new PendingUpdate(p.getString("sourceId"), pc, p.getString("text"));
        }
        return new NetBook(id, sourceId, detailUrl, item.optString("title", ""),
                item.optString("author", ""), unique, localCount, lastTitle, pending,
                item.optLong("updatedAt", 0L));
    }

    static JSONObject toJson(NetBook book) throws JSONException {
        JSONObject item = new JSONObject();
        item.put("bookId", book.bookId);
        item.put("sourceId", book.sourceId);
        item.put("detailUrl", book.detailUrl);
        item.put("title", book.title);
        item.put("author", book.author);
        item.put("updatedAt", book.updatedAt);
        item.put("localCount", book.localCount);
        item.put("lastLocalTitle", book.lastLocalTitle);
        item.put("chapters", chaptersJson(book.chapters));
        if (book.pending != null) {
            JSONObject p = new JSONObject();
            p.put("sourceId", book.pending.sourceId);
            p.put("chapters", chaptersJson(book.pending.chapters));
            p.put("text", book.pending.text);
            item.put("pending", p);
        }
        return item;
    }

    private static JSONArray chaptersJson(List<SourceClient.Chapter> list) throws JSONException {
        JSONArray chapters = new JSONArray();
        for (SourceClient.Chapter chapter : list) {
            JSONObject entry = new JSONObject();
            entry.put("title", chapter.title);
            entry.put("url", chapter.url);
            chapters.put(entry);
        }
        return chapters;
    }

    private void persist(Map<Long, NetBook> books) throws SourceRuleException {
        try {
            JSONArray array = new JSONArray();
            for (NetBook book : books.values()) array.put(toJson(book));
            JSONObject root = new JSONObject();
            root.put("schema", STORE_SCHEMA);
            root.put("books", array);
            byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_FILE_BYTES) {
                throw new SourceRuleException("网络书记录超过大小上限，未保存（原记录未改动）");
            }
            writeAtomic(bytes);
            cache = books;
        } catch (JSONException impossible) {
            throw new SourceRuleException("保存网络书记录失败：序列化异常", impossible);
        } catch (IOException failed) {
            throw new SourceRuleException("保存网络书记录失败：无法写入内部存储", failed);
        }
    }

    private void writeAtomic(byte[] bytes) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("cannot create " + dir);
        }
        File temp = new File(dir, TEMP_NAME);
        try (FileOutputStream output = new FileOutputStream(temp, false)) {
            output.write(bytes);
            output.flush();
            output.getFD().sync();
        }
        try {
            Files.move(temp.toPath(), file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException failed) {
            // The old library.json is never deleted; only the temp copy is discarded.
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            if (failed instanceof IOException) throw (IOException) failed;
            throw new IOException("cannot replace " + file, failed);
        }
    }

    private static byte[] readLimited(File source) throws IOException {
        try (InputStream input = new FileInputStream(source)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream(8192);
            byte[] buffer = new byte[8192];
            int total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_FILE_BYTES) throw new IOException("file too large");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    // ------------------------------------------------------------------- data model

    /** One shelf book linked to its web origin. Immutable. */
    public static final class NetBook {
        /** Local {@link BookStore} id. */
        public final long bookId;
        public final String sourceId;
        public final String detailUrl;
        public final String title;
        public final String author;
        /** Chapters already contained in the local text, in reading order. */
        public final List<SourceClient.Chapter> chapters;
        public final long updatedAt;
        /**
         * Chapters really stored in the local text. After a source switch {@link #chapters} is the new
         * site's catalog prefix and its size can differ; numbering and display use this instead.
         */
        public final int localCount;
        /** Title of the last chapter really stored in the local text: the switch anchor. */
        public final String lastLocalTitle;
        /** Journal of an update batch whose text may already be in the book; null when none. */
        public final PendingUpdate pending;

        NetBook(long bookId, String sourceId, String detailUrl, String title, String author,
                List<SourceClient.Chapter> chapters, long updatedAt) {
            this(bookId, sourceId, detailUrl, title, author, chapters, chapters.size(),
                    lastTitleOf(chapters), null, updatedAt);
        }

        NetBook(long bookId, String sourceId, String detailUrl, String title, String author,
                List<SourceClient.Chapter> chapters, int localCount, String lastLocalTitle,
                PendingUpdate pending, long updatedAt) {
            this.bookId = bookId;
            this.sourceId = sourceId == null ? "" : sourceId;
            this.detailUrl = detailUrl == null ? "" : detailUrl;
            this.title = title == null ? "" : title;
            this.author = author == null ? "" : author;
            this.chapters = Collections.unmodifiableList(new ArrayList<>(chapters));
            this.localCount = localCount;
            this.lastLocalTitle = lastLocalTitle == null ? "" : lastLocalTitle;
            this.pending = pending;
            this.updatedAt = updatedAt;
        }

        /** Copy with the batch journaled. Pure. Refuses a second batch or an oversized text. */
        NetBook withPending(List<SourceClient.Chapter> got, String text) throws SourceRuleException {
            if (pending != null) throw new SourceRuleException("这本书有未完成的更新，请先恢复更新");
            if (got == null || got.isEmpty() || text == null || text.isEmpty()) {
                throw new SourceRuleException("更新批次为空");
            }
            if (text.length() > MAX_PENDING_CHARS) throw new SourceRuleException("单次更新内容过大");
            return new NetBook(bookId, sourceId, detailUrl, title, author, chapters, localCount,
                    lastLocalTitle, new PendingUpdate(sourceId, got, text), updatedAt);
        }

        /** Copy with the pending batch counted as stored. Pure; requires a pending batch. */
        NetBook committed() {
            if (pending == null) return this;
            List<SourceClient.Chapter> merged = new ArrayList<>(chapters);
            Set<String> known = new HashSet<>();
            for (SourceClient.Chapter chapter : merged) known.add(chapter.url);
            for (SourceClient.Chapter chapter : pending.chapters) {
                if (known.add(chapter.url)) merged.add(chapter);
            }
            return new NetBook(bookId, sourceId, detailUrl, title, author, merged,
                    localCount + pending.chapters.size(), lastTitleOf(pending.chapters), null,
                    System.currentTimeMillis());
        }

        /** A search-result view of this book, for calling {@link SourceClient#chapters}. */
        public SourceClient.SearchResult asSearchResult() {
            return new SourceClient.SearchResult(sourceId, title, author, detailUrl, "");
        }
    }

    /** The exact batch of an update: what to append to the book text and which chapters it contains. */
    public static final class PendingUpdate {
        public final String sourceId;
        public final List<SourceClient.Chapter> chapters;
        /** Exact text handed to BookStore, replayed unchanged on retry. */
        public final String text;

        PendingUpdate(String sourceId, List<SourceClient.Chapter> chapters, String text) {
            this.sourceId = sourceId == null ? "" : sourceId;
            this.chapters = Collections.unmodifiableList(new ArrayList<>(chapters));
            this.text = text;
        }

        public List<String> titles() {
            List<String> out = new ArrayList<>();
            for (SourceClient.Chapter chapter : chapters) out.add(chapter.title);
            return out;
        }
    }

    /** What {@link #planSwitch} found; {@link #ok} false means nothing may be applied. */
    public static final class SwitchPlan {
        public final boolean ok;
        /** Reason when not ok, empty otherwise. */
        public final String message;
        /** How many imported titles were found in the new source. */
        public final int matchedCount;
        public final int importedCount;
        /** Title of the last imported chapter that exists in the new source. */
        public final String anchorTitle;
        /** New-source chapters that will count as already imported. */
        public final List<SourceClient.Chapter> importedAfter;
        /** New-source chapters after the anchor: the next ones to fetch with 追更. */
        public final List<SourceClient.Chapter> pending;

        SwitchPlan(boolean ok, String message, int matchedCount, int importedCount, String anchorTitle,
                   List<SourceClient.Chapter> importedAfter, List<SourceClient.Chapter> pending) {
            this.ok = ok;
            this.message = message;
            this.matchedCount = matchedCount;
            this.importedCount = importedCount;
            this.anchorTitle = anchorTitle;
            this.importedAfter = importedAfter;
            this.pending = pending;
        }

        static SwitchPlan failed(String message) {
            return new SwitchPlan(false, message, 0, 0, "", Collections.<SourceClient.Chapter>emptyList(),
                    Collections.<SourceClient.Chapter>emptyList());
        }
    }
}
