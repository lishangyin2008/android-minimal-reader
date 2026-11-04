package com.quietreader.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Searchable, multi-select book chooser used by the shelf's group controls. The manager owns only
 * the overlay and selection state; the catalogue write is delegated to {@link BookStore}'s
 * transactional batch APIs, which change the group id without touching reading progress.
 *
 * <p>Opening with a focused shelf book preselects it. The primary action names a one-book move
 * explicitly, while two or more selections use a batch label. This is the individual-book entry
 * point because ShelfView currently has no long-press callback and must not be changed by this
 * feature.
 */
final class GroupBookManager {
    interface Listener {
        /** Called on the UI thread after a successful atomic move and before the overlay closes. */
        void onMoveFinished(int movedCount, long targetGroupId, String targetName, String message);
    }

    private static final long NEW_GROUP_TARGET = Long.MIN_VALUE + 1L;
    private final Activity activity;
    private final Palette palette;
    private final BookStore store;
    private final List<Book> allBooks;
    private final List<ShelfGroup> groups;
    private final long currentGroupId;
    private final long focusedBookId;
    private final Listener listener;
    private final GroupBookSelection selection = new GroupBookSelection();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "group-book-move");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<Long, CheckBox> rowChecks = new HashMap<>();
    private final List<Long> targetIds = new ArrayList<>();

    private Dialog dialog;
    private EditText search;
    private EditText newGroupName;
    private CheckBox currentGroupOnly;
    private TextView selectedCount;
    private TextView status;
    private TextView empty;
    private Button selectAll;
    private Button clearSelection;
    private Button moveAction;
    private Button close;
    private Spinner targetSpinner;
    private LinearLayout newGroupRow;
    private LinearLayout bookList;
    private List<Book> visibleBooks = new ArrayList<>();
    private boolean busy;

    private GroupBookManager(Activity activity, Palette palette, BookStore store,
                             List<Book> books, List<ShelfGroup> groups,
                             long currentGroupId, long focusedBookId, Listener listener) {
        this.activity = activity;
        this.palette = palette;
        this.store = store;
        this.allBooks = books == null ? new ArrayList<>() : new ArrayList<>(books);
        this.groups = groups == null ? new ArrayList<>() : new ArrayList<>(groups);
        this.currentGroupId = currentGroupId;
        this.focusedBookId = focusedBookId;
        this.listener = listener;
        if (focusedBookId > 0) selection.setSelected(focusedBookId, true);
        selection.retainOnly(this.allBooks);
        ensureUngroupedGroup();
    }

    static GroupBookManager show(Activity activity, Palette palette, BookStore store,
                                 List<Book> books, List<ShelfGroup> groups,
                                 long currentGroupId, long focusedBookId, Listener listener) {
        GroupBookManager manager = new GroupBookManager(activity, palette, store, books, groups,
                currentGroupId, focusedBookId, listener);
        manager.open();
        return manager;
    }

    void close() {
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        worker.shutdownNow();
    }

    private void open() {
        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(ignored -> worker.shutdownNow());

        FrameLayout scrim = new FrameLayout(activity);
        scrim.setBackgroundColor(palette.scrim);
        scrim.setPadding(dp(14), dp(28), dp(14), dp(24));

        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(16), dp(18), dp(16));
        panel.setBackground(roundRect(palette.paper, 22, 0, 0));
        panel.setElevation(dp(18));
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        scrim.addView(panel, panelParams);

        panel.addView(header());
        panel.addView(label("搜索书名或作者", 12, palette.muted, 2));
        search = field("搜索书名或作者");
        search.setSingleLine(true);
        search.setContentDescription("搜索书名或作者");
        panel.addView(search, rowParams(0, 0, 10));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { renderBooks(); }
        });

        currentGroupOnly = new CheckBox(activity);
        currentGroupOnly.setText("只显示当前分组：" + groupName(currentGroupId));
        currentGroupOnly.setTextColor(palette.ink);
        currentGroupOnly.setTextSize(14);
        currentGroupOnly.setChecked(true);
        currentGroupOnly.setButtonTintList(android.content.res.ColorStateList.valueOf(palette.accent));
        currentGroupOnly.setPadding(dp(2), dp(3), dp(2), dp(3));
        currentGroupOnly.setOnCheckedChangeListener((button, checked) -> renderBooks());
        panel.addView(currentGroupOnly, rowParams(0, 0, 4));

        LinearLayout selectionTools = new LinearLayout(activity);
        selectionTools.setOrientation(LinearLayout.HORIZONTAL);
        selectionTools.setGravity(Gravity.CENTER_VERTICAL);
        selectedCount = label("已选 0 本", 13, palette.ink, 0);
        selectedCount.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        selectionTools.addView(selectedCount, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        selectAll = button("全选当前分组", false);
        selectAll.setOnClickListener(v -> {
            int total = selection.selectAll(visibleBooks);
            syncCheckboxes();
            updateSelectionState();
            if (total == 0) showStatus("没有可选择的书籍", palette.muted);
        });
        selectionTools.addView(selectAll, compactButtonParams(0, 4));
        clearSelection = button("清空", false);
        clearSelection.setOnClickListener(v -> {
            selection.clear();
            syncCheckboxes();
            updateSelectionState();
            showStatus("已清空选择", palette.muted);
        });
        selectionTools.addView(clearSelection, compactButtonParams(6, 0));
        panel.addView(selectionTools, rowParams(0, 2, 5));

        status = label("选择一本书，或勾选多本一起移动。", 12, palette.muted, 0);
        status.setMinHeight(dp(30));
        status.setGravity(Gravity.CENTER_VERTICAL);
        panel.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, dp(2), 0, dp(4));
        bookList = new LinearLayout(activity);
        bookList.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(bookList, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        empty = label("", 13, palette.muted, 0);
        empty.setGravity(Gravity.CENTER);
        empty.setVisibility(View.GONE);
        panel.addView(empty, rowParams(0, 4, 6));

        panel.addView(targetSection());
        moveAction = button("先选择书籍", true);
        moveAction.setEnabled(false);
        moveAction.setOnClickListener(v -> submitMove());
        panel.addView(moveAction, rowParams(0, 9, 0));

        dialog.setContentView(scrim);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        renderBooks();
        dialog.show();
        window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
    }

    private View header() {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout copy = new LinearLayout(activity);
        copy.setOrientation(LinearLayout.VERTICAL);
        TextView title = label("管理书籍分组", 20, palette.ink, 0);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        copy.addView(title);
        TextView subtitle = label(groupName(currentGroupId) + " · " + allBooks.size() + " 本书",
                12, palette.muted, 3);
        copy.addView(subtitle);
        row.addView(copy, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        close = button("关闭", false);
        close.setOnClickListener(v -> dialog.dismiss());
        row.addView(close, compactButtonParams(12, 0));
        return row;
    }

    private View targetSection() {
        LinearLayout section = new LinearLayout(activity);
        section.setOrientation(LinearLayout.VERTICAL);
        section.addView(label("移动到", 12, palette.muted, 7));

        targetIds.clear();
        List<String> names = new ArrayList<>();
        for (ShelfGroup group : groups) {
            targetIds.add(group.id);
            names.add(group.name + (group.id == currentGroupId ? "（当前）" : ""));
        }
        targetIds.add(NEW_GROUP_TARGET);
        names.add("新建分组…");

        targetSpinner = new Spinner(activity);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity,
                android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        targetSpinner.setAdapter(adapter);
        targetSpinner.setContentDescription("选择目标分组");
        int initial = preferredTargetIndex();
        targetSpinner.setSelection(initial, false);
        section.addView(targetSpinner, rowParams(0, 4, 0));

        newGroupRow = new LinearLayout(activity);
        newGroupRow.setOrientation(LinearLayout.VERTICAL);
        newGroupName = field("新分组名称");
        newGroupName.setSingleLine(true);
        newGroupName.setHint("新分组名称");
        newGroupName.setContentDescription("新分组名称");
        newGroupRow.addView(newGroupName, rowParams(0, 0, 7));
        newGroupRow.setVisibility(targetIds.get(initial) == NEW_GROUP_TARGET ? View.VISIBLE : View.GONE);
        section.addView(newGroupRow);

        targetSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                boolean create = position >= 0 && position < targetIds.size()
                        && targetIds.get(position) == NEW_GROUP_TARGET;
                newGroupRow.setVisibility(create ? View.VISIBLE : View.GONE);
                if (create) newGroupName.requestFocus();
                updateSelectionState();
            }

            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        return section;
    }

    private int preferredTargetIndex() {
        int current = -1;
        for (int i = 0; i < groups.size(); i++) {
            long id = groups.get(i).id;
            if (id == currentGroupId) current = i;
            else if (current < 0) return i;
        }
        return current >= 0 ? current : Math.max(0, targetIds.size() - 1);
    }

    private void renderBooks() {
        if (bookList == null) return;
        String query = search == null ? "" : search.getText().toString();
        long scope = currentGroupOnly != null && currentGroupOnly.isChecked()
                ? currentGroupId : GroupBookSelection.ALL_GROUPS;
        List<Long> known = new ArrayList<>();
        for (ShelfGroup group : groups) known.add(group.id);
        visibleBooks = GroupBookSelection.filter(allBooks, query, scope, known);

        bookList.removeAllViews();
        rowChecks.clear();
        for (Book book : visibleBooks) bookList.addView(bookRow(book), rowParams(0, 0, 4));

        boolean noVisible = visibleBooks.isEmpty();
        if (noVisible) {
            String message;
            if (allBooks.isEmpty()) message = "书架还是空的";
            else if (currentGroupOnly != null && currentGroupOnly.isChecked()
                    && query.trim().isEmpty()) message = "当前分组没有书籍，可取消上方限制查看全部书籍";
            else message = "没有匹配的书籍";
            empty.setText(message);
            empty.setVisibility(View.VISIBLE);
        } else {
            empty.setVisibility(View.GONE);
        }
        selectAll.setText(GroupBookSelection.selectAllLabel(
                currentGroupOnly != null && currentGroupOnly.isChecked(), query));
        updateSelectionState();
    }

    private View bookRow(Book book) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(6), dp(8), dp(6));
        row.setBackground(roundRect(selection.contains(book.id) ? palette.selected : palette.field,
                12, 1, palette.hairline));

        CheckBox check = new CheckBox(activity);
        check.setChecked(selection.contains(book.id));
        check.setText(book.title + "\n" + bookSubtitle(book));
        check.setTextColor(palette.ink);
        check.setTextSize(14);
        check.setLineSpacing(0, 1.08f);
        check.setButtonTintList(android.content.res.ColorStateList.valueOf(palette.accent));
        check.setContentDescription((selection.contains(book.id) ? "已选择，" : "未选择，")
                + "《" + book.title + "》，" + bookSubtitle(book));
        check.setOnCheckedChangeListener((button, checked) -> {
            selection.setSelected(book.id, checked);
            row.setBackground(roundRect(checked ? palette.selected : palette.field,
                    12, 1, palette.hairline));
            updateSelectionState();
        });
        row.addView(check, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rowChecks.put(book.id, check);

        Button single = button("仅此本", false);
        single.setContentDescription("只选择《" + book.title + "》");
        single.setOnClickListener(v -> {
            selection.clear();
            selection.setSelected(book.id, true);
            syncCheckboxes();
            updateSelectionState();
            showStatus("已选择《" + book.title + "》，请选择目标分组", palette.ink);
        });
        row.addView(single, compactButtonParams(8, 0));
        return row;
    }

    private String bookSubtitle(Book book) {
        String group = groupName(GroupBookSelection.effectiveGroupId(book, groupIds()));
        String progress;
        if (book.chapterCount > 0 && book.currentChapter > 0) {
            progress = "第 " + book.currentChapter + "/" + book.chapterCount + " 章";
        } else {
            progress = book.lastOffset > 0 ? "已开始阅读" : "未读";
        }
        String author = book.author.trim().isEmpty() ? "未知作者" : book.author.trim();
        return author + " · " + group + " · " + progress;
    }

    private void syncCheckboxes() {
        for (Map.Entry<Long, CheckBox> entry : rowChecks.entrySet()) {
            boolean checked = selection.contains(entry.getKey());
            if (entry.getValue().isChecked() != checked) entry.getValue().setChecked(checked);
        }
    }

    private void updateSelectionState() {
        if (selectedCount == null) return;
        int count = selection.count();
        selectedCount.setText("已选 " + count + " 本");
        clearSelection.setEnabled(count > 0 && !busy);
        selectAll.setEnabled(!busy && !visibleBooks.isEmpty());
        Book only = count == 1 ? findBook(selection.selectedIds().get(0)) : null;
        moveAction.setText(GroupBookSelection.moveActionLabel(count, only == null ? "" : only.title));
        boolean creating = selectedTargetId() == NEW_GROUP_TARGET;
        boolean validName = !creating || ShelfGroup.cleanName(newGroupName.getText().toString()) != null;
        moveAction.setEnabled(count > 0 && validName && !busy && store != null);
    }

    private void submitMove() {
        if (busy || store == null) return;
        List<Long> ids = selection.selectedIds();
        if (ids.isEmpty()) {
            showStatus("请先选择至少一本书", palette.danger);
            return;
        }
        long targetId = selectedTargetId();
        String requestedName = targetId == NEW_GROUP_TARGET
                ? ShelfGroup.cleanName(newGroupName.getText().toString()) : null;
        if (targetId == NEW_GROUP_TARGET && requestedName == null) {
            showStatus("分组名无效、过长或使用了保留名称", palette.danger);
            return;
        }
        String targetName = targetId == NEW_GROUP_TARGET
                ? requestedName : groupName(targetId);
        Book only = ids.size() == 1 ? findBook(ids.get(0)) : null;
        String message = GroupBookSelection.successMessage(
                ids.size(), only == null ? "" : only.title, targetName);
        InputMethodManager keyboard = (InputMethodManager) activity.getSystemService(
                Context.INPUT_METHOD_SERVICE);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(moveAction.getWindowToken(), 0);
        setBusy(true);
        showStatus("正在移动…", palette.muted);
        worker.execute(() -> {
            boolean ok;
            long movedTargetId = targetId;
            try {
                if (targetId == NEW_GROUP_TARGET) {
                    movedTargetId = store.moveBooksToNewGroup(ids, requestedName);
                    ok = movedTargetId > ShelfGroup.UNGROUPED_ID;
                } else {
                    ok = store.moveBooksToGroup(ids, targetId);
                }
            } catch (RuntimeException failure) {
                ok = false;
            }
            boolean moved = ok;
            long finalTargetId = movedTargetId;
            activity.runOnUiThread(() -> finishMove(moved, ids.size(), finalTargetId,
                    targetName, message));
        });
    }

    private void finishMove(boolean ok, int count, long targetId, String targetName, String message) {
        if (activity.isFinishing() || activity.isDestroyed()
                || dialog == null || !dialog.isShowing()) return;
        setBusy(false);
        if (!ok) {
            showStatus("移动失败；书籍和阅读进度未改变", palette.danger);
            Toast.makeText(activity, "移动失败，请重试", Toast.LENGTH_SHORT).show();
            return;
        }
        dialog.dismiss();
        if (listener != null) listener.onMoveFinished(count, targetId, targetName, message);
    }

    private void setBusy(boolean value) {
        busy = value;
        dialog.setCancelable(!value);
        dialog.setCanceledOnTouchOutside(!value);
        close.setEnabled(!value);
        search.setEnabled(!value);
        currentGroupOnly.setEnabled(!value);
        targetSpinner.setEnabled(!value);
        newGroupName.setEnabled(!value);
        for (CheckBox check : rowChecks.values()) check.setEnabled(!value);
        updateSelectionState();
    }

    private long selectedTargetId() {
        int position = targetSpinner == null ? -1 : targetSpinner.getSelectedItemPosition();
        if (position < 0 || position >= targetIds.size()) return ShelfGroup.UNGROUPED_ID;
        return targetIds.get(position);
    }

    private Book findBook(long id) {
        for (Book book : allBooks) if (book.id == id) return book;
        return null;
    }

    private List<Long> groupIds() {
        List<Long> ids = new ArrayList<>();
        for (ShelfGroup group : groups) ids.add(group.id);
        return ids;
    }

    private String groupName(long id) {
        for (ShelfGroup group : groups) if (group.id == id) return group.name;
        return id == ShelfGroup.UNGROUPED_ID ? ShelfGroup.UNGROUPED_NAME : "未知分组";
    }

    private void ensureUngroupedGroup() {
        for (ShelfGroup group : groups) if (group.isUngrouped()) return;
        groups.add(0, ShelfGroup.ungrouped());
    }

    private void showStatus(String text, int color) {
        status.setText(text);
        status.setTextColor(color);
    }

    private TextView label(String text, int size, int color, int top) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setLineSpacing(0, 1.08f);
        view.setPadding(0, dp(top), 0, 0);
        return view;
    }

    private EditText field(String hint) {
        EditText view = new EditText(activity);
        view.setHint(hint);
        view.setHintTextColor(palette.muted);
        view.setTextColor(palette.ink);
        view.setTextSize(15);
        view.setSingleLine(true);
        view.setPadding(dp(12), dp(9), dp(12), dp(9));
        view.setBackground(roundRect(palette.field, 11, 1, palette.hairline));
        return view;
    }

    private Button button(String text, boolean primary) {
        Button button = new Button(activity);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(primary ? 14 : 12);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setPadding(dp(12), dp(7), dp(12), dp(7));
        button.setTextColor(primary ? palette.onAccent : palette.ink);
        button.setBackground(roundRect(primary ? palette.accent : palette.field,
                11, primary ? 0 : 1, primary ? 0 : palette.hairline));
        return button;
    }

    private GradientDrawable roundRect(int fill, int radiusDp, int strokeDp, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) drawable.setStroke(dp(strokeDp), stroke);
        return drawable;
    }

    private LinearLayout.LayoutParams rowParams(int left, int top, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(dp(left), dp(top), 0, dp(bottom));
        return params;
    }

    private LinearLayout.LayoutParams compactButtonParams(int left, int right) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(dp(left), 0, dp(right), 0);
        return params;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
