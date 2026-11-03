package com.quietreader.app;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Owns the user's book sources: one JSON file inside the app's private storage plus an in-memory
 * copy. The file is replaced atomically (write temp, fsync, {@code rename(2)} through
 * {@link Files#move}) so a crash or a bad import can never leave a half-written list behind: the
 * previous file is never deleted first, and a failed replace leaves it exactly as it was.
 *
 * <p>Every method is synchronous and must be called off the main thread. Nothing in this class
 * touches the network: importing from a link is an explicit
 * {@link SourceClient#fetchSourceJson(String)} call made by the caller first.</p>
 *
 * <p>Source rules are user data. They are never logged; error messages are returned to the UI only.</p>
 */
public final class SourceRepository {
    /** Hard limit for one import payload (the JSON text itself). */
    public static final int MAX_IMPORT_BYTES = 256 * 1024;
    /** Hard limit for the stored collection. */
    public static final int MAX_SOURCES = 200;

    private static final String FILE_NAME = "sources.json";
    private static final int STORE_SCHEMA = 1;

    private final File dir;
    private final File file;
    private List<BookSource> cache;
    private String warning = "";

    public SourceRepository(Context context) {
        Context app = context == null ? null : context.getApplicationContext();
        Context base = app == null ? context : app;
        if (base == null) throw new IllegalArgumentException("SourceRepository 需要 Context");
        this.dir = new File(base.getFilesDir(), "sources");
        this.file = new File(dir, FILE_NAME);
    }

    /** All sources in insertion order. Returns an empty list when nothing has been imported yet. */
    public synchronized List<BookSource> list() {
        return new ArrayList<>(load());
    }

    /** Lookup by stable id or by base URL; null when unknown. */
    public synchronized BookSource get(String idOrBaseUrl) {
        if (idOrBaseUrl == null) return null;
        String needle = idOrBaseUrl.trim();
        for (BookSource source : load()) {
            if (source.id.equals(needle) || source.baseUrl.equalsIgnoreCase(needle)) return source;
        }
        return null;
    }

    /**
     * Imports one source object, an array of sources, or an envelope {@code {"sources":[...]}}.
     * Every entry is validated first; if any entry is invalid nothing is written and a
     * {@link SourceRuleException} explaining the first problem is thrown. Existing sources are
     * updated in place when the id or the base URL matches, keeping their id and enabled flag.
     *
     * <p>An entry whose identity is ambiguous — its {@code id} already belongs to one stored source
     * while its {@code baseUrl} belongs to a different one — is refused instead of being merged,
     * because honouring it would either silently steal another source's identity or store the same
     * site twice. The check runs over the whole batch before anything is written, so a rejected
     * import leaves the existing file untouched.</p>
     *
     * @throws SourceRuleException when the text is too large, is not JSON, has no entries, any entry
     *     fails validation, ids and base URLs cross-conflict, or persistence fails
     */
    public synchronized ImportResult importJson(String json) throws SourceRuleException {
        if (json == null || json.trim().isEmpty()) throw new SourceRuleException("导入内容为空");
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_IMPORT_BYTES) {
            throw new SourceRuleException("导入内容过大（" + bytes + " 字节，上限 " + MAX_IMPORT_BYTES + " 字节）");
        }

        List<BookSource> parsed = parseImport(json);

        List<BookSource> current = load();
        // Reject ambiguous identities before touching anything: a batch is all-or-nothing.
        checkImportConflicts(current, parsed);

        Map<String, BookSource> byId = new LinkedHashMap<>();
        Map<String, BookSource> byBase = new LinkedHashMap<>();
        for (BookSource existing : current) {
            byId.put(existing.id, existing);
            byBase.put(existing.baseUrl.toLowerCase(Locale.ROOT), existing);
        }

        int added = 0;
        int updated = 0;
        for (BookSource incoming : parsed) {
            BookSource existing = byId.get(incoming.id);
            if (existing == null) existing = byBase.get(incoming.baseUrl.toLowerCase(Locale.ROOT));
            BookSource stored;
            if (existing == null) {
                stored = incoming;
                byBase.put(stored.baseUrl.toLowerCase(Locale.ROOT), stored);
                added++;
            } else {
                byId.remove(existing.id);
                byBase.remove(existing.baseUrl.toLowerCase(Locale.ROOT));
                stored = incoming.withIdentity(existing.id, existing.enabled);
                updated++;
            }
            byId.put(stored.id, stored);
            byBase.put(stored.baseUrl.toLowerCase(Locale.ROOT), stored);
        }

        List<BookSource> merged = new ArrayList<>(byId.values());
        if (merged.size() > MAX_SOURCES) {
            throw new SourceRuleException("书源数量超过上限 " + MAX_SOURCES + " 个，未做任何修改");
        }
        write(merged);
        cache = merged;
        return new ImportResult(added, updated, merged.size());
    }

    /**
     * Refuses an incoming batch whose identity is ambiguous: an entry may not carry an {@code id}
     * that already belongs to one stored source while its {@code baseUrl} belongs to a different
     * one. Without this check the merge would rewrite the id-matching source with the other site's
     * rules and keep both, leaving two sources that answer to the same site.
     *
     * <p>Package-visible and free of I/O so the rule can be unit-tested without a {@code Context}.</p>
     *
     * @throws SourceRuleException describing the first conflicting entry
     */
    static void checkImportConflicts(List<BookSource> current, List<BookSource> incoming)
            throws SourceRuleException {
        if (current == null || incoming == null) return;
        Map<String, BookSource> byId = new LinkedHashMap<>();
        Map<String, BookSource> byBase = new LinkedHashMap<>();
        for (BookSource existing : current) {
            byId.put(existing.id, existing);
            byBase.put(existing.baseUrl.toLowerCase(Locale.ROOT), existing);
        }
        for (BookSource source : incoming) {
            BookSource sameId = byId.get(source.id);
            BookSource sameBase = byBase.get(source.baseUrl.toLowerCase(Locale.ROOT));
            if (sameId != null && sameBase != null && sameId != sameBase) {
                throw new SourceRuleException("书源「" + source.name + "」的 id " + source.id + " 属于「"
                        + sameId.name + "」，但地址 " + source.baseUrl + " 属于「" + sameBase.name
                        + "」，id 与地址交叉冲突，无法安全合并，未做任何修改");
            }
        }
    }

    /** The whole collection as pretty JSON, suitable for a file export and for re-import. */
    public synchronized String exportJson() throws SourceRuleException {
        List<BookSource> sources = load();
        try {
            JSONArray array = new JSONArray();
            for (BookSource source : sources) array.put(source.toJson());
            JSONObject root = new JSONObject();
            root.put("schema", STORE_SCHEMA);
            root.put("sources", array);
            return root.toString(2);
        } catch (JSONException impossible) {
            throw new SourceRuleException("导出书源失败：序列化异常", impossible);
        }
    }

    /** Enables or disables one source; returns false when the id is unknown. */
    public synchronized boolean setEnabled(String id, boolean enabled) {
        if (id == null || id.trim().isEmpty()) return false;
        String needle = id.trim();
        List<BookSource> sources = load();
        boolean changed = false;
        List<BookSource> next = new ArrayList<>(sources.size());
        for (BookSource source : sources) {
            if (source.id.equals(needle) || source.baseUrl.equalsIgnoreCase(needle)) {
                next.add(source.withEnabled(enabled));
                changed = true;
            } else {
                next.add(source);
            }
        }
        if (!changed) return false;
        try {
            write(next);
            cache = next;
            return true;
        } catch (SourceRuleException failed) {
            warning = failed.getMessage();
            return false;
        }
    }

    /** Removes one source by id or base URL; returns false when nothing matched. */
    public synchronized boolean remove(String id) {
        if (id == null || id.trim().isEmpty()) return false;
        String needle = id.trim();
        List<BookSource> sources = load();
        List<BookSource> next = new ArrayList<>(sources.size());
        boolean removed = false;
        for (BookSource source : sources) {
            if (source.id.equals(needle) || source.baseUrl.equalsIgnoreCase(needle)) removed = true;
            else next.add(source);
        }
        if (!removed) return false;
        try {
            write(next);
            cache = next;
            return true;
        } catch (SourceRuleException failed) {
            warning = failed.getMessage();
            return false;
        }
    }

    /**
     * Non-fatal problem from the last load or write (for example a corrupt file that was ignored).
     * Empty when everything is fine; meant for a one-line UI hint.
     */
    public synchronized String lastWarning() {
        return warning;
    }

    private List<BookSource> load() {
        if (cache != null) return cache;
        List<BookSource> loaded = new ArrayList<>();
        if (!file.isFile()) {
            cache = loaded;
            return cache;
        }
        String text;
        try {
            text = new String(readLimited(file, MAX_IMPORT_BYTES * 8), StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            warning = "读取书源文件失败，已按空列表处理";
            cache = loaded;
            return cache;
        }
        try {
            JSONObject root = new JSONObject(text);
            JSONArray array = root.optJSONArray("sources");
            if (array == null) {
                warning = "书源文件格式不正确，已按空列表处理";
                cache = loaded;
                return cache;
            }
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object == null) continue;
                try {
                    loaded.add(BookSource.fromJson(object, "第 " + (i + 1) + " 个书源"));
                } catch (SourceRuleException skipped) {
                    // A single damaged entry must not take the whole list down.
                    warning = "已跳过 1 个无法解析的书源";
                }
            }
        } catch (JSONException unreadable) {
            warning = "书源文件损坏，已按空列表处理";
            loaded.clear();
        }
        cache = loaded;
        return cache;
    }

    /**
     * The pure parse step of {@link #importJson(String)}: native or Legado JSON (object, array or
     * {@code {"sources":[...]}} envelope) to validated sources, de-duplicated by id. No I/O, so it is
     * unit-testable without a {@code Context}.
     */
    static List<BookSource> parseImport(String json) throws SourceRuleException {
        if (json == null || json.trim().isEmpty()) throw new SourceRuleException("导入内容为空");
        List<JSONObject> payload = readPayload(json.trim());
        Map<String, BookSource> parsedById = new LinkedHashMap<>();
        for (int i = 0; i < payload.size(); i++) {
            String hint = payload.size() == 1 ? "书源" : "第 " + (i + 1) + " 个书源";
            BookSource source = BookSource.fromJson(payload.get(i), hint);
            BookSource sameId = parsedById.get(source.id);
            if (sameId != null && !sameId.baseUrl.equalsIgnoreCase(source.baseUrl)) {
                throw new SourceRuleException("导入内容里有多个书源共用 id " + source.id
                        + " 却是不同站点，无法安全合并，未做任何修改");
            }
            parsedById.put(source.id, source);
        }
        if (parsedById.isEmpty()) throw new SourceRuleException("没有找到可导入的书源");
        return new ArrayList<>(parsedById.values());
    }

    private static List<JSONObject> readPayload(String text) throws SourceRuleException {
        List<JSONObject> objects = new ArrayList<>();
        char first = text.charAt(0);
        if (first == '[') {
            JSONArray array;
            try {
                array = new JSONArray(text);
            } catch (JSONException malformed) {
                throw new SourceRuleException("导入内容不是合法的 JSON 数组", malformed);
            }
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object == null) throw new SourceRuleException("第 " + (i + 1) + " 个条目不是 JSON 对象");
                objects.add(object);
            }
            if (objects.isEmpty()) throw new SourceRuleException("导入数组为空");
            return objects;
        }
        if (first != '{') throw new SourceRuleException("导入内容既不是 JSON 对象也不是 JSON 数组");
        JSONObject root;
        try {
            root = new JSONObject(text);
        } catch (JSONException malformed) {
            throw new SourceRuleException("导入内容不是合法的 JSON 对象", malformed);
        }
        JSONArray nested = root.has("sources") ? root.optJSONArray("sources") : null;
        if (nested != null) {
            for (int i = 0; i < nested.length(); i++) {
                JSONObject object = nested.optJSONObject(i);
                if (object == null) throw new SourceRuleException("第 " + (i + 1) + " 个条目不是 JSON 对象");
                objects.add(object);
            }
            if (objects.isEmpty()) throw new SourceRuleException("导入数组为空");
            return objects;
        }
        objects.add(root);
        return objects;
    }

    private void write(List<BookSource> sources) throws SourceRuleException {
        try {
            JSONArray array = new JSONArray();
            for (BookSource source : sources) array.put(source.toJson());
            JSONObject root = new JSONObject();
            root.put("schema", STORE_SCHEMA);
            root.put("sources", array);
            byte[] bytes = root.toString(2).getBytes(StandardCharsets.UTF_8);
            writeAtomicFile(file, bytes);
        } catch (JSONException impossible) {
            throw new SourceRuleException("保存书源失败：序列化异常", impossible);
        } catch (IOException failed) {
            throw new SourceRuleException("保存书源失败：无法写入内部存储", failed);
        }
    }

    /**
     * Replaces {@code target} with {@code bytes} through {@code <name>.tmp} and an atomic move.
     *
     * <p>The previous file is never deleted first: {@link Files#move} with
     * {@link StandardCopyOption#ATOMIC_MOVE} maps to {@code rename(2)} on Android, so the swap is
     * all-or-nothing. If the move fails, the old file is still there, only the temporary file is
     * removed, and the exception is propagated — the caller never ends up with a deleted list.</p>
     *
     * <p>Package-visible and static so it can be exercised from a plain JVM unit test.</p>
     */
    static void writeAtomicFile(File target, byte[] bytes) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("无法创建目录 " + parent);
        }
        File temp = new File(parent, target.getName() + ".tmp");
        try (FileOutputStream output = new FileOutputStream(temp, false)) {
            output.write(bytes);
            output.flush();
            output.getFD().sync();
        } catch (IOException failed) {
            deleteQuietly(temp);
            throw failed;
        }
        Path from = temp.toPath();
        Path to = target.toPath();
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            // Same filesystem on Android, so this is still a rename; never deletes the target first.
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failed) {
            deleteQuietly(temp);
            throw failed;
        }
    }

    private static void deleteQuietly(File file) {
        if (file == null) return;
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException ignored) {
            // A leftover temp file is harmless; the target was never touched.
        }
    }

    private static byte[] readLimited(File source, int maxBytes) throws IOException {
        try (InputStream input = new FileInputStream(source)) {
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

    /** What one import changed. */
    public static final class ImportResult {
        public final int added;
        public final int updated;
        /** Number of sources stored after the import. */
        public final int total;

        ImportResult(int added, int updated, int total) {
            this.added = added;
            this.updated = updated;
            this.total = total;
        }

        @Override public String toString() {
            return "新增 " + added + " 个，更新 " + updated + " 个，共 " + total + " 个书源";
        }
    }
}
