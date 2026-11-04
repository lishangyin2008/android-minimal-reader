package com.quietreader.app;

import android.content.Context;
import android.content.SharedPreferences;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Explicit opt-in fixture library. Ownership is recorded by id, never inferred from names. */
final class DemoShelves {
    private DemoShelves() { }

    static int add(Context context, BookStore store) {
        SharedPreferences prefs = context.getSharedPreferences("demo_shelves_v1", Context.MODE_PRIVATE);
        Set<String> bookIds = new HashSet<>(prefs.getStringSet("books", new HashSet<>()));
        Set<String> groupIds = new HashSet<>(prefs.getStringSet("groups", new HashSet<>()));
        if (!bookIds.isEmpty() || !groupIds.isEmpty()) return 0;
        String batch = UUID.randomUUID().toString();
        String[] themes = {"山野", "海岸", "星空", "街巷", "远行"};
        String[] titles = {"晨光来信", "风的笔记", "雨后小径", "云边散步", "灯下故事", "四季手札",
                "月色旅人", "旧城回声", "林间驿站", "午后漫游", "微光集", "归途"};
        int added = 0;
        for (int g = 0; g < themes.length; g++) {
            long group = store.createGroup("演示·" + themes[g]);
            if (group <= 0) continue; // A pre-existing user group is never reused or claimed.
            groupIds.add(Long.toString(group));
            prefs.edit().putStringSet("groups", new HashSet<>(groupIds)).commit();
            for (int i = 0; i < titles.length; i++) {
                String title = themes[g] + "·" + titles[i];
                String text = "书名：" + title + "\n作者：静读演示\n\n第一章 清晨\n"
                        + "这是静读原创的演示短文，用来检查书架的间距、循环和选书效果。\n"
                        + "风穿过窗边，纸上的光慢慢移动。我们沿着小路出发，记下沿途的颜色。\n"
                        + "\n第二章 归来\n晚灯亮起，旅人把今天的故事写进手札。\n"
                        + "演示批次 " + batch + " / " + g + " / " + i;
                Book book = store.add(title + ".txt", text.getBytes(StandardCharsets.UTF_8));
                if (book == null) continue;
                bookIds.add(Long.toString(book.id));
                prefs.edit().putStringSet("books", new HashSet<>(bookIds)).commit();
                store.moveToGroup(book.id, group);
                added++;
            }
        }
        return added;
    }

    static boolean clear(Context context, BookStore store) {
        SharedPreferences prefs = context.getSharedPreferences("demo_shelves_v1", Context.MODE_PRIVATE);
        for (String id : new HashSet<>(prefs.getStringSet("books", new HashSet<>()))) {
            store.remove(Long.parseLong(id));
        }
        for (String id : new HashSet<>(prefs.getStringSet("groups", new HashSet<>()))) {
            // Any real books the user moved into an example group go to 未分组.
            store.deleteGroup(Long.parseLong(id));
        }
        Set<String> remainingBooks = new HashSet<>();
        Set<String> remainingGroups = new HashSet<>();
        Set<String> ownedBooks = prefs.getStringSet("books", new HashSet<>());
        Set<String> ownedGroups = prefs.getStringSet("groups", new HashSet<>());
        for (Book book : store.list()) {
            String id = Long.toString(book.id);
            if (ownedBooks.contains(id)) remainingBooks.add(id);
        }
        for (ShelfGroup group : store.listGroups()) {
            String id = Long.toString(group.id);
            if (ownedGroups.contains(id)) remainingGroups.add(id);
        }
        prefs.edit().putStringSet("books", remainingBooks).putStringSet("groups", remainingGroups).commit();
        return remainingBooks.isEmpty() && remainingGroups.isEmpty();
    }
}
