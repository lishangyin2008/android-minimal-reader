package com.quietreader.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Focused JVM checks for group search/selection and the owned integration contracts.
 *
 * <p>Run from the repository root with the project JDK:
 * {@code javac -encoding UTF-8 -d .tools/group-tests
 * app/src/main/java/com/quietreader/app/Book.java
 * app/src/main/java/com/quietreader/app/ShelfGroup.java
 * app/src/main/java/com/quietreader/app/GroupBookSelection.java
 * tests/GroupBookSelectionTest.java}
 * then {@code java -cp .tools/group-tests com.quietreader.app.GroupBookSelectionTest}.
 */
public final class GroupBookSelectionTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        filteringAndScope();
        selectionIsDeduplicatedAndFilterStable();
        labelsNameSingleBook();
        ownedIntegrationContracts();
        System.out.println("GroupBookSelectionTest: " + checks + " checks passed");
    }

    private static void filteringAndScope() {
        List<ShelfGroup> groups = Arrays.asList(
                ShelfGroup.ungrouped(), new ShelfGroup(7, "长篇", 1), new ShelfGroup(9, "短篇", 2));
        List<Long> known = Arrays.asList(0L, 7L, 9L);
        Book first = book(1, "Alpha 笔记", "林间", 7);
        Book second = book(2, "夜读", "Beta Writer", 9);
        Book dangling = book(3, "月下观测", "", 404);
        List<Book> books = Arrays.asList(first, second, dangling);

        eq(Arrays.asList(first), GroupBookSelection.filter(books, "", 7, known),
                "current group scope");
        eq(Arrays.asList(dangling), GroupBookSelection.filter(books, "", 0, known),
                "dangling group falls back to ungrouped");
        eq(Arrays.asList(second), GroupBookSelection.filter(books, "  beta ",
                        GroupBookSelection.ALL_GROUPS, known),
                "author search is trimmed and case-insensitive");
        eq(Arrays.asList(dangling), GroupBookSelection.filter(books, "月下",
                GroupBookSelection.ALL_GROUPS, known), "title search in all-books scope");
        eq(3, GroupBookSelection.filter(books, "", GroupBookSelection.ALL_GROUPS, known).size(),
                "all-books scope includes every book");
        eq(0, GroupBookSelection.filter(books, "not present", 7, known).size(),
                "empty filtered result");
    }

    private static void selectionIsDeduplicatedAndFilterStable() {
        GroupBookSelection selection = new GroupBookSelection();
        selection.setSelected(1, true);
        selection.setSelected(1, true);
        selection.setSelected(3, true);
        eq(2, selection.count(), "duplicate selection is ignored");
        eq(Arrays.asList(1L, 3L), selection.selectedIds(), "selection keeps click order");

        selection.selectAll(Arrays.asList(book(2, "Two", "", 0), book(3, "Three", "", 0)));
        eq(3, selection.count(), "select all adds only new ids");
        eq(true, selection.contains(1), "select all preserves selection outside filter");

        List<Book> live = Arrays.asList(book(2, "Two", "", 0), book(3, "Three", "", 0));
        selection.retainOnly(live);
        eq(Arrays.asList(3L, 2L), selection.selectedIds(), "deleted books are pruned");
        selection.clear();
        eq(0, selection.count(), "clear empties selection");
        GroupBookSelection invalid = new GroupBookSelection();
        invalid.setSelected(-1, true);
        eq(0, invalid.count(), "invalid ids never selected");
    }

    private static void labelsNameSingleBook() {
        eq("将《风从麦田来》移入目标分组",
                GroupBookSelection.moveActionLabel(1, "风从麦田来"), "single action names title");
        eq("移动已选 4 本到目标分组",
                GroupBookSelection.moveActionLabel(4, ""), "batch action shows count");
        eq("已将《风从麦田来》移入“通勤”",
                GroupBookSelection.successMessage(1, "风从麦田来", "通勤"),
                "single success names title and group");
        eq("已将 3 本书移入“未分组”",
                GroupBookSelection.successMessage(3, "", "未分组"),
                "batch success names group");
        eq("全选当前分组", GroupBookSelection.selectAllLabel(true, ""),
                "current group select-all label");
        eq("全选筛选结果", GroupBookSelection.selectAllLabel(true, "雨"),
                "filtered select-all label");
    }

    private static void ownedIntegrationContracts() throws Exception {
        String store = read("app/src/main/java/com/quietreader/app/BookStore.java");
        String activity = read("app/src/main/java/com/quietreader/app/MainActivity.java");
        String manager = read("app/src/main/java/com/quietreader/app/GroupBookManager.java");

        ok(store.contains("boolean moveBooksToGroup(List<Long> bookIds, long groupId)"),
                "store exposes transactional batch move");
        ok(store.contains("long moveBooksToNewGroup(List<Long> bookIds, String name)"),
                "store exposes atomic create-and-move");
        String moveRows = methodBody(store, "private static boolean moveRows(");
        ok(moveRows.contains("values.put(\"group_id\", groupId)"),
                "batch update writes group membership");
        ok(!moveRows.contains("last_offset") && !moveRows.contains("reading_millis")
                        && !moveRows.contains("chapter_count") && !moveRows.contains("values.put(\"id\""),
                "batch update does not rewrite book id or reading progress columns");
        ok(store.contains("if (!moveRows(database, ids, groupId)) return false;")
                        && store.contains("database.setTransactionSuccessful();"),
                "missing book rolls back the batch");

        ok(activity.contains("public void onOpenGroupManager()"),
                "MainActivity exposes the root-owned manager callback");
        ok(activity.contains("GroupBookManager.show("),
                "MainActivity opens the full chooser");
        ok(activity.contains("GroupBookSelection.successMessage(1,title,targetName)"),
                "legacy focused-book move reports the explicit title");
        ok(activity.contains("groupBookManager.close()"),
                "activity teardown closes the chooser");

        ok(manager.contains("搜索书名或作者"), "manager has searchable book list");
        ok(manager.contains("全选") && manager.contains("清空"),
                "manager has select-all and clear controls");
        ok(manager.contains("只显示当前分组")
                        && manager.contains("GroupBookSelection.ALL_GROUPS"),
                "manager supports current and all-book scopes");
        ok(manager.contains("新建分组") && manager.contains("moveBooksToNewGroup"),
                "manager supports existing and new target groups");
        ok(manager.contains("selectedCount.setText(\"已选 \""),
                "selected count remains visible");
        ok(manager.contains("仅此本"),
                "per-book action is offered in the manager");
        ok(manager.contains("GroupBookSelection.moveActionLabel"),
                "single and batch actions use explicit labels");
    }

    private static Book book(long id, String title, String author, long groupId) {
        return new Book(id, title, author, 1000, 120, 50L, groupId, 5000L, 12, 2);
    }

    private static String read(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        if (start < 0) return "";
        int depth = 0;
        int open = source.indexOf('{', start);
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return source.substring(open, i + 1);
        }
        return source.substring(open);
    }

    private static void eq(Object actual, Object expected, String message) {
        checks++;
        if (actual == null ? expected != null : !actual.equals(expected)) {
            throw new AssertionError(message + ": expected " + expected + " but was " + actual);
        }
    }

    private static void ok(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
}
