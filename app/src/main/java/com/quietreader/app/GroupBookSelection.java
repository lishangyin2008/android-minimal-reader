package com.quietreader.app;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure selection and search state for {@link GroupBookManager}. Keeping this independent of
 * Android lets the filtering and multi-select rules run as plain JVM tests.
 */
final class GroupBookSelection {
    /** Scope sentinel used by the manager's "all books" view. */
    static final long ALL_GROUPS = Long.MIN_VALUE;

    private final LinkedHashSet<Long> selected = new LinkedHashSet<>();

    int count() {
        return selected.size();
    }

    boolean contains(long bookId) {
        return selected.contains(bookId);
    }

    void setSelected(long bookId, boolean checked) {
        if (bookId <= 0) return;
        if (checked) selected.add(bookId);
        else selected.remove(bookId);
    }

    /** Adds every id in the current filtered list while preserving selections outside the filter. */
    int selectAll(Collection<Book> visible) {
        if (visible == null) return 0;
        for (Book book : visible) if (book != null && book.id > 0) selected.add(book.id);
        return selected.size();
    }

    void clear() {
        selected.clear();
    }

    /** Drops selected ids that have disappeared since the manager opened. */
    void retainOnly(Collection<Book> available) {
        Set<Long> live = new LinkedHashSet<>();
        if (available != null) {
            for (Book book : available) if (book != null && book.id > 0) live.add(book.id);
        }
        selected.retainAll(live);
    }

    List<Long> selectedIds() {
        return new ArrayList<>(selected);
    }

    /**
     * Books in source order matching the title/author query and the chosen shelf scope. Books
     * pointing at a deleted group are treated as ungrouped, matching the shelf's fallback rule.
     */
    static List<Book> filter(List<Book> source, String query, long scopeGroupId,
                             Collection<Long> knownGroupIds) {
        List<Book> result = new ArrayList<>();
        if (source == null) return result;
        String needle = normalized(query);
        for (Book book : source) {
            if (book == null) continue;
            long owner = effectiveGroupId(book, knownGroupIds);
            if (scopeGroupId != ALL_GROUPS && owner != scopeGroupId) continue;
            if (!needle.isEmpty()
                    && !normalized(book.title).contains(needle)
                    && !normalized(book.author).contains(needle)) continue;
            result.add(book);
        }
        return result;
    }

    static long effectiveGroupId(Book book, Collection<Long> knownGroupIds) {
        if (book == null) return ShelfGroup.UNGROUPED_ID;
        if (knownGroupIds == null || knownGroupIds.contains(book.groupId)) return book.groupId;
        return ShelfGroup.UNGROUPED_ID;
    }

    static String selectAllLabel(boolean currentGroupOnly, String query) {
        if (query != null && !query.trim().isEmpty()) return "全选筛选结果";
        return currentGroupOnly ? "全选当前分组" : "全选全部书籍";
    }

    static String moveActionLabel(int count, String singleTitle) {
        if (count <= 0) return "先选择书籍";
        if (count == 1) return "将《" + safeTitle(singleTitle) + "》移入目标分组";
        return "移动已选 " + count + " 本到目标分组";
    }

    static String successMessage(int count, String singleTitle, String targetName) {
        String target = safeGroupName(targetName);
        if (count == 1) return "已将《" + safeTitle(singleTitle) + "》移入“" + target + "”";
        return "已将 " + count + " 本书移入“" + target + "”";
    }

    private static String normalized(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static String safeTitle(String title) {
        String value = title == null ? "" : title.trim();
        return value.isEmpty() ? "未命名书籍" : value;
    }

    private static String safeGroupName(String name) {
        String value = name == null ? "" : name.trim();
        return value.isEmpty() ? ShelfGroup.UNGROUPED_NAME : value;
    }
}
