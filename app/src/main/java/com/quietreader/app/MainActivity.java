package com.quietreader.app;

import android.animation.*;
import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends androidx.activity.ComponentActivity
        implements HomeSceneView.Listener, ShelfView.Listener, ShelfChromeListener {
    /**
     * Entry point for the book source feature. The shelf's "书源" button (and the home "更多" button)
     * call {@link #openSources()}, which forwards here; set it once from onCreate or a feature wiring class.
     */
    interface SourcesHost { void onOpenSources(MainActivity host); }
    private SourcesHost sourcesHost;
    void setSourcesHost(SourcesHost host) { sourcesHost = host; }
    void openSources() {
        if(sourcesHost!=null) sourcesHost.onOpenSources(this); else showSources();
    }

    /** Text length and chapter heading offsets of one book, scanned off the main thread. */
    private static final class TextStats {
        final int length; final int[] chapterOffsets;
        TextStats(int length,int[] chapterOffsets) { this.length=length; this.chapterOffsets=chapterOffsets; }
        int chapterAt(int offset) {
            int n=0;
            for(int start:chapterOffsets) { if(start<=offset) n++; else break; }
            return n;
        }
    }
    private static final String KEY_READING = "reading";
    private static final String KEY_SHELF = "shelf";
    private static final String KEY_BOOK = "book_id";
    private static final int REQUEST_IMPORT = 1001;
    private static final int REQUEST_SOURCE_FILE = 1002;
    private static final int MAX_SOURCE_FILE_BYTES = 256 * 1024;
    /** The 书源 screen while it is shown over the app; null otherwise. */
    private View sourceView;
    /** Import cap: a book bigger than this is refused before it is ever read into memory. */
    private static final int MAX_IMPORT_BYTES = 16 * 1024 * 1024;
    /** Bundled sample books, registered into the library on first run. */
    private static final String[] SEED_BOOKS = {
            "current_book.txt",
            "books/山静日长 - 沈砚.txt",
            "books/纸上还乡 - 林间.txt",
            "books/潮汐图书馆 - 白露.txt",
            "books/慢城手记 - 周迟.txt",
            "books/旧巷灯火 - 顾南.txt",
            "books/星河邮差 - 纸间示例.txt",
            "books/雨停之前 - 纸间示例.txt",
            "books/山海小站 - 纸间示例.txt",
            "books/风从麦田来 - 纸间示例.txt",
            "books/一间修理铺 - 纸间示例.txt",
            "books/月下观测手册 - 纸间示例.txt"
    };

    private FrameLayout root, stage, shelfLayer;
    private HomeSceneView scene;
    /** One shelf per group, side by side in a HorizontalPager (Compose); {@link #pagerView} is its host view. */
    private final ShelfPagerState pager = new ShelfPagerState();
    private View pagerView;
    /** Full searchable group chooser while open; owned here so activity teardown closes it. */
    private GroupBookManager groupBookManager;
    private static final String PREFS_SHELF = "shelf_state";
    private static final String KEY_GROUP = "group_id";
    private long savedGroupId = Long.MIN_VALUE;
    private final ShelfChromeState chrome = new ShelfChromeState();
    private List<ShelfGroup> groups = new ArrayList<>();
    private long currentGroupId = ShelfGroup.UNGROUPED_ID;
    /** Book centred on the shelf right now; drives the info panel and "move to group". */
    private long focusedId = -1;
    private final ReadingSession session = new ReadingSession();
    private long sessionBookId = -1;
    private boolean resumed;
    private final java.util.Map<Long,TextStats> stats = new java.util.HashMap<>();
    private final java.util.Set<Long> scanning = new java.util.HashSet<>();
    private final ExecutorService scanner = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "book-scan");
        thread.setDaemon(true);
        return thread;
    });
    private ReaderView reader;
    private LinearLayout navigation;
    private Palette palette;
    private BookStore store;
    private List<Book> books = new ArrayList<>();
    private Book current;
    private TxtBook currentText;
    private ValueAnimator animation;
    private boolean reading, shelfOpen, restoreShelf;
    private long pendingBookId = -1;
    private long restoreBookId = -1;
    /** Serial, daemon: reading positions are written off the main thread. */
    private final ExecutorService io = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "book-io");
        thread.setDaemon(true);
        return thread;
    });
    private final PathInterpolator ease = new PathInterpolator(.2f, .75f, .25f, 1);

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        palette=new Palette((getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES);
        Window window=getWindow();
        if(Build.VERSION.SDK_INT>=28) {
            WindowManager.LayoutParams attributes=window.getAttributes();
            attributes.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(attributes);
        }
        if(Build.VERSION.SDK_INT>=30) window.setDecorFitsSystemWindows(false);
        window.setStatusBarColor(Color.TRANSPARENT); window.setNavigationBarColor(Color.TRANSPARENT);
        root=new FrameLayout(this); root.setBackgroundColor(palette.background);
        stage=new FrameLayout(this); root.addView(stage,new FrameLayout.LayoutParams(-1,-1));
        root.setOnApplyWindowInsetsListener((view,insets)->{
            // Always honour the visible system insets: when the bars really are hidden they report 0,
            // and when hiding is ignored (multi-window, some ROMs) the text stays clear of them.
            int left,top,right,bottom;
            if(Build.VERSION.SDK_INT>=30) {
                android.graphics.Insets safe=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                left=safe.left;top=safe.top;right=safe.right;bottom=safe.bottom;
            } else { left=insets.getSystemWindowInsetLeft();top=insets.getSystemWindowInsetTop();right=insets.getSystemWindowInsetRight();bottom=insets.getSystemWindowInsetBottom(); }
            view.setPadding(left,top,right,bottom); return insets;
        });
        reader=new ReaderView(this,palette,(offset,fraction)->{
            Book book=current;
            if(store!=null&&book!=null) io.execute(()->store.savePosition(book.id,offset));
        });
        eightbitlab.com.blurview.BlurTarget readerBackdrop = new eightbitlab.com.blurview.BlurTarget(this);
        readerBackdrop.addView(reader,new FrameLayout.LayoutParams(-1,-1));
        stage.addView(readerBackdrop,new FrameLayout.LayoutParams(-1,-1));
        scene=new HomeSceneView(this,palette,this); stage.addView(scene,new FrameLayout.LayoutParams(-1,-1));
        pager.setChrome(chrome);
        pager.setInteractive(false);
        pagerView=ShelfPagerFactory.create(this,palette,pager,this,this);
        // The shelf pager (one Canvas shelf per group), then the Compose header row / info panel / group manager on top.
        shelfLayer=new FrameLayout(this);
        shelfLayer.setBackgroundColor(palette.background);
        shelfLayer.addView(pagerView,new FrameLayout.LayoutParams(-1,-1));
        shelfLayer.addView(ShelfChromeFactory.chrome(this,palette,chrome,this),new FrameLayout.LayoutParams(-1,-1));
        shelfLayer.setVisibility(View.GONE);
        stage.addView(shelfLayer,new FrameLayout.LayoutParams(-1,-1));
        navigation=createNavigation(); stage.addView(navigation,new FrameLayout.LayoutParams(dp(52),dp(128)));
        scene.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->placeNavigation());
        setContentView(root); root.requestApplyInsets();
        reading=saved!=null&&saved.getBoolean(KEY_READING,false);
        shelfOpen=false;
        restoreShelf=saved!=null&&saved.getBoolean(KEY_SHELF,false);
        restoreBookId=saved==null?-1:saved.getLong(KEY_BOOK,-1);
        showCommittedState();
        loadLibrary();
        getOnBackPressedDispatcher().addCallback(this,new androidx.activity.OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed(){goBack();}
        });
    }

    // ---------------------------------------------------------------- library

    private void loadLibrary() {
        new Thread(() -> {
            BookStore created=null;
            List<Book> list=new ArrayList<>();
            List<ShelfGroup> loadedGroups=new ArrayList<>();
            loadedGroups.add(ShelfGroup.ungrouped());
            Book first=null;
            TxtBook text=TxtBook.error("请确认本地书籍文件可用");
            try {
                created=new BookStore(this);
                created.seedFromAssets(SEED_BOOKS);
                list=created.list();
                loadedGroups=created.listGroups();
                if(!list.isEmpty()) {
                    first=restoreBookId>=0?byId(list,restoreBookId):null;
                    if(first==null) first=list.get(0);
                    text=parse(created,first);
                } else {
                    text=TxtBook.error("书架还是空的");
                }
            } catch(Throwable storageTrouble) {
                text=TxtBook.error("书架读取失败");
            }
            Book picked=first;
            List<Book> catalogue=list;
            BookStore opened=created;
            TxtBook parsed=text;
            List<ShelfGroup> shelfGroups=loadedGroups;
            runOnUiThread(() -> {
                if(isFinishing()||isDestroyed()) return;
                store=opened; books=catalogue; groups=shelfGroups;
                // The selected shelf group survives restarts; only a first run follows the open book.
                long storedGroup=getSharedPreferences(PREFS_SHELF,MODE_PRIVATE).getLong(KEY_GROUP,Long.MIN_VALUE);
                if(storedGroup!=Long.MIN_VALUE&&hasGroup(storedGroup)) currentGroupId=storedGroup;
                else if(picked!=null&&hasGroup(picked.groupId)) currentGroupId=picked.groupId;
                savedGroupId=currentGroupId;
                applyBook(picked,parsed);
                showCommittedState();
                if(restoreShelf) { restoreShelf=false; openShelf(); }
            });
        },"load-library").start();
    }

    private static Book byId(List<Book> catalogue,long id) {
        for(Book book:catalogue) if(book.id==id) return book;
        return null;
    }

    private TxtBook parse(BookStore source,Book book) {
        byte[] bytes=source.read(book);
        return bytes==null?TxtBook.error("这本书打不开了"):TxtBook.parse(bytes,book.title);
    }

    private void applyBook(Book book,TxtBook text) {
        current=book; currentText=text;
        scene.setBook(text);
        reader.setBook(text.title,text.text,book==null?0:book.lastOffset,book==null?-1:book.id);
        if(book!=null) {
            focusedId=book.id; // the shelf group stays as the user left it
            if(!stats.containsKey(book.id)&&scanning.add(book.id)&&!text.text.isEmpty()) {
                BookStore source=store; String body=text.text; Book scanned=book;
                scanner.execute(() -> { // chapter scan of the already parsed text, never on the UI thread
                    TextStats done=scanText(body);
                    if(source!=null) source.saveChapterStats(scanned.id,done.chapterOffsets.length,done.chapterAt(scanned.lastOffset));
                    runOnUiThread(() -> {
                        scanning.remove(scanned.id);
                        if(isFinishing()||isDestroyed()) return;
                        stats.put(scanned.id,done);
                        if(scanned.id==focusedId) updateInfo();
                    });
                });
            }
        }
        refreshShelf();
        refreshReadingFraction();
    }

    // ---------------------------------------------------------------- groups and statistics

    private static TextStats scanText(String text) {
        List<ChapterIndex.Entry> entries=ChapterIndex.scan(text);
        int[] offsets=new int[entries.size()];
        for(int i=0;i<offsets.length;i++) offsets[i]=entries.get(i).offset;
        return new TextStats(text.length(),offsets);
    }

    private boolean hasGroup(long id) {
        for(ShelfGroup group:groups) if(group.id==id) return true;
        return false;
    }

    /** Books on one group's shelf. A book whose group no longer exists falls back to the ungrouped shelf. */
    private List<Book> booksInGroup(long groupId) {
        List<Book> result=new ArrayList<>();
        for(Book book:books) {
            long owner=hasGroup(book.groupId)?book.groupId:ShelfGroup.UNGROUPED_ID;
            if(owner==groupId) result.add(book);
        }
        return result;
    }

    private static boolean containsBook(List<Book> list,long id) {
        for(Book book:list) if(book.id==id) return true;
        return false;
    }

    /** Rebuilds the visible shelf for {@link #currentGroupId}; keeps the focused book when it is still there. */
    private void refreshShelf() { refreshShelf(-1); }

    /**
     * Pushes every group's books to the pager. The selected group stays where it is; each group keeps its
     * own centred book. {@code reveal} (>= 0) centres that book on whichever shelf holds it.
     */
    private void refreshShelf(long reveal) {
        if(pagerView==null) return;
        if(!hasGroup(currentGroupId)) currentGroupId=ShelfGroup.UNGROUPED_ID;
        List<ShelfPage> pages=new ArrayList<>();
        for(ShelfGroup group:groups) pages.add(new ShelfPage(group.id,group.name,booksInGroup(group.id)));
        pager.setGroups(pages);
        pager.setSelectedGroupId(currentGroupId);
        List<Book> inGroup=booksInGroup(currentGroupId);
        if(reveal>=0&&containsBook(inGroup,reveal)) focusedId=reveal;
        long selected=focusedId;
        if(!containsBook(inGroup,selected)) selected=pager.getFocusedBookId(currentGroupId);
        if(!containsBook(inGroup,selected)) selected=current!=null&&containsBook(inGroup,current.id)?current.id
                :inGroup.isEmpty()?-1:inGroup.get(0).id;
        focusedId=selected;
        // One focus request at a time: a reveal wins, otherwise keep the page on the selected book.
        if(reveal>=0) pager.setSelectedBookId(reveal);
        else if(selected>=0) pager.setSelectedBookId(selected);
        rememberGroup();
        pushChrome();
    }

    private void rememberGroup() {
        if(savedGroupId==currentGroupId) return;
        savedGroupId=currentGroupId;
        getSharedPreferences(PREFS_SHELF,MODE_PRIVATE).edit().putLong(KEY_GROUP,currentGroupId).apply();
    }

    private void pushChrome() {
        List<ShelfGroupItem> items=new ArrayList<>();
        for(ShelfGroup group:groups) items.add(new ShelfGroupItem(group.id,group.name,booksInGroup(group.id).size()));
        chrome.setGroups(items);
        chrome.setSelectedGroupId(currentGroupId);
        updateInfo();
    }

    private void updateInfo() {
        Book book=findBook(focusedId);
        if(book==null) { chrome.setInfo(null); return; }
        TextStats known=stats.get(book.id);
        int percent=-1, chapter=book.currentChapter, chapters=book.chapterCount;
        if(known!=null) {
            percent=book.percent(known.length);
            chapters=known.chapterOffsets.length;
            chapter=chapters==0?0:Math.max(1,known.chapterAt(book.lastOffset));
        } else {
            if(book.lastOffset==0) percent=0;
            requestStats(book);
        }
        chrome.setInfo(new ShelfBookInfo(book.id,book.groupId,book.title,book.author,book.readingMillis,percent,chapter,chapters));
    }

    /** Text length and chapter headings come from the real parsed book; scanned once per book, in the background. */
    private void requestStats(Book book) {
        if(store==null||stats.containsKey(book.id)||!scanning.add(book.id)) return;
        BookStore source=store;
        scanner.execute(() -> {
            TextStats result=null;
            try {
                byte[] bytes=source.read(book);
                if(bytes!=null) result=scanText(TxtBook.parse(bytes,book.title).text);
            } catch(Throwable unreadable) { result=null; }
            TextStats done=result;
            if(done!=null) source.saveChapterStats(book.id,done.chapterOffsets.length,done.chapterAt(book.lastOffset));
            runOnUiThread(() -> {
                scanning.remove(book.id);
                if(isFinishing()||isDestroyed()||done==null) return;
                stats.put(book.id,done);
                if(book.id==focusedId) updateInfo();
            });
        });
    }

    /** Re-reads books and groups from SQLite after every queued write has landed, then runs {@code after} on the UI thread. */
    private void reload(Runnable after) {
        BookStore source=store;
        if(source==null) return;
        io.execute(() -> {
            List<Book> freshBooks=source.list();
            List<ShelfGroup> freshGroups=source.listGroups();
            runOnUiThread(() -> {
                if(isFinishing()||isDestroyed()) return;
                books=freshBooks; groups=freshGroups;
                if(after!=null) after.run();
            });
        });
    }

    @Override public void onFocus(long bookId) {
        focusedId=bookId;
        updateInfo();
    }

    private boolean demoBusy;

    @Override public void onAddDemoShelves() { changeDemoShelves(false); }
    @Override public void onClearDemoShelves() { changeDemoShelves(true); }

    private void changeDemoShelves(boolean clear) {
        BookStore source = store;
        if (source == null || demoBusy) return;
        demoBusy = true;
        long previousBook = current == null ? -1L : current.id;
        io.execute(() -> {
            String message;
            try {
                if (clear) { message = DemoShelves.clear(this, source) ? "演示数据已清除" : "部分演示数据未能清除，请重试"; }
                else {
                    int count = DemoShelves.add(this, source);
                    message = count > 0 ? "已添加 " + count + " 本演示书" : "已有演示数据，或演示分组名称已被使用";
                }
            } catch (RuntimeException failure) { message = "演示数据操作未完成，请重试"; }
            Book replacement = null;
            TxtBook replacementText = null;
            if (clear) {
                List<Book> remaining = source.list();
                boolean missing = true;
                for (Book book : remaining) if (book.id == previousBook) missing = false;
                if (missing && !remaining.isEmpty()) {
                    replacement = remaining.get(0);
                    try {
                        byte[] bytes = source.read(replacement);
                        if (bytes != null) replacementText = TxtBook.parse(bytes, replacement.title);
                    } catch (RuntimeException unreadable) { replacementText = null; }
                }
            }
            Book fallback = replacement;
            TxtBook fallbackText = replacementText;
            String result = message;
            runOnUiThread(() -> {
                demoBusy = false;
                if (isFinishing() || isDestroyed()) return;
                reload(() -> {
                    if (current != null && findBook(current.id) == null) {
                        if (fallback != null && fallbackText != null) applyBook(fallback, fallbackText);
                        else applyBook(null, new TxtBook("静读", "", "书架还是空的，导入一本书开始阅读。"));
                    }
                    focusedId = -1;
                    refreshShelf();
                    toast(result);
                });
            });
        });
    }

    @Override public void onGroupSelected(long groupId) {
        if(!hasGroup(groupId)||groupId==currentGroupId) return;
        // The pager has already landed (or, for accessibility actions, will glide there); every group
        // keeps its own centred book, so nothing is rebuilt here.
        currentGroupId=groupId;
        pager.setSelectedGroupId(groupId);
        List<Book> inGroup=booksInGroup(groupId);
        long selected=pager.getFocusedBookId(groupId);
        if(!containsBook(inGroup,selected)) selected=inGroup.isEmpty()?-1:inGroup.get(0).id;
        focusedId=selected;
        rememberGroup();
        pushChrome();
    }

    @Override public void onReorderGroups(List<Long> orderedGroupIds) {
        BookStore source=store; if(source==null) return;
        List<Long> order=new ArrayList<>(orderedGroupIds);
        io.execute(() -> {
            boolean ok=source.reorderGroups(order);
            runOnUiThread(() -> {
                if(!ok) { toast("排序失败"); return; }
                reload(this::refreshShelf);
            });
        });
    }

    @Override public void onCreateGroup(String name) {
        BookStore source=store; if(source==null) return;
        io.execute(() -> {
            long id=source.createGroup(name);
            runOnUiThread(() -> {
                if(id<0) { toast("分组名无效或已存在"); return; }
                reload(() -> { currentGroupId=id; focusedId=-1; refreshShelf(); });
            });
        });
    }

    @Override public void onRenameGroup(long groupId,String name) {
        BookStore source=store; if(source==null) return;
        io.execute(() -> {
            boolean ok=source.renameGroup(groupId,name);
            runOnUiThread(() -> {
                if(!ok) { toast("名称无效或已存在"); return; }
                reload(this::pushChrome);
            });
        });
    }

    @Override public void onDeleteGroup(long groupId) {
        BookStore source=store; if(source==null) return;
        io.execute(() -> {
            boolean ok=source.deleteGroup(groupId);
            runOnUiThread(() -> {
                if(!ok) { toast("删除失败"); return; }
                reload(() -> {
                    if(currentGroupId==groupId) { currentGroupId=ShelfGroup.UNGROUPED_ID; focusedId=-1; }
                    refreshShelf();
                });
            });
        });
    }

    @Override public void onMoveBook(long groupId) {
        BookStore source=store; long bookId=focusedId;
        if(source==null||bookId<0) return;
        Book focused=findBook(bookId);
        String title=focused==null?"":focused.title;
        String targetName=groupName(groupId);
        io.execute(() -> {
            boolean ok=source.moveToGroup(bookId,groupId);
            runOnUiThread(() -> {
                if(!ok) { toast("移动失败"); return; }
                reload(() -> {
                    focusedId=-1;
                    refreshShelf();
                    toast(GroupBookSelection.successMessage(1,title,targetName));
                });
            });
        });
    }

    /**
     * Opens the full book chooser. ShelfChrome will expose this as its manager/entry callback; it is
     * intentionally not annotated {@code @Override} until the root-owned interface adds the method.
     * The focused shelf book starts selected so a one-book move names that book explicitly, while
     * search, current/all scopes and multi-select cover the rest.
     */
    @Override public void onOpenGroupManager() {
        BookStore source=store;
        if(source==null) { toast("书架还在加载"); return; }
        if(groupBookManager!=null) groupBookManager.close();
        groupBookManager=GroupBookManager.show(this,palette,source,books,groups,
                currentGroupId,focusedId,(count,targetId,targetName,message) -> {
                    groupBookManager=null;
                    reload(() -> {
                        focusedId=-1;
                        refreshShelf();
                        toast(message);
                    });
                });
    }

    private String groupName(long groupId) {
        for(ShelfGroup group:groups) if(group.id==groupId) return group.name;
        return groupId==ShelfGroup.UNGROUPED_ID?ShelfGroup.UNGROUPED_NAME:"未知分组";
    }

    @Override public void onSources() { openSources(); }

    // ---------------------------------------------------------------- reading time

    /** Counts only while the reader is on screen and the activity is resumed; flushes on every other state. */
    private void updateSession() {
        if(reading&&resumed&&current!=null) {
            if(sessionBookId!=current.id) { flushSession(); sessionBookId=current.id; }
            session.resume();
        } else flushSession();
    }

    private void flushSession() {
        long millis=session.pauseAndDrain();
        long id=sessionBookId;
        BookStore source=store;
        if(millis>0&&id>0&&source!=null) {
            TextStats known=stats.get(id);
            int offset=reader==null?0:reader.getOffset();
            io.execute(() -> {
                source.addReadingTime(id,millis);
                if(known!=null&&known.chapterOffsets.length>0)
                    source.saveChapterStats(id,known.chapterOffsets.length,known.chapterAt(offset));
            });
        }
    }

    private Book findBook(long id) {
        for(Book book:books) if(book.id==id) return book;
        return null;
    }

    private void openBook(Book target,boolean thenRead) {
        pendingBookId=target.id;
        // Remember where the spine sat on screen so the cover can be pulled out of the shelf.
        android.graphics.RectF flyFrom=shelfOpen?pager.spineBounds(target.id):null;
        closeShelf();
        if(target.id==(current==null?-1:current.id)&&currentText!=null) {
            if(thenRead&&!reading) {
                scene.setAlpha(1f);scene.setTranslationY(0);navigation.setVisibility(View.INVISIBLE);
                if(flyFrom!=null&&!flyFrom.isEmpty())
                    scene.flyInFrom(flyFrom,()->{ if(!reading&&!shelfOpen) settle(true); });
                else settle(true);
            }
            return;
        }
        if(store==null) return;
        new Thread(() -> {
            TxtBook parsed=null;
            try {
                byte[] bytes=store.read(target);
                if(bytes!=null) parsed=TxtBook.parse(bytes,target.title);
            } catch(Throwable unreadable) {
                parsed=null;
            }
            TxtBook result=parsed;
            runOnUiThread(() -> {
                if(isFinishing()||isDestroyed()) return;
                if(target.id!=pendingBookId) return; // a later tap already won
                if(result==null) { toast("这本书打不开了"); return; }
                List<Book> refreshed=store.list();
                if(!refreshed.isEmpty()) books=refreshed;
                applyBook(target,result);
                io.execute(()->store.touch(target.id));
                if(thenRead&&!reading) {
                    scene.setAlpha(1f);scene.setTranslationY(0);
                    navigation.setVisibility(View.INVISIBLE);
                    if(flyFrom!=null&&!flyFrom.isEmpty()) {
                        // Spine flies up into the home position, then the cover turns to open the book.
                        scene.flyInFrom(flyFrom,()->{ if(!reading&&!shelfOpen) settle(true); });
                    } else settle(true);
                }
            });
        },"open-book").start();
    }

    /** Home shows a quiet progress line, so it needs the same logical position the reader keeps. */
    private void refreshReadingFraction() {
        if(scene==null) return;
        scene.setReadingFraction(current==null||currentText==null||currentText.text.isEmpty()?0
                :(float)reader.getOffset()/currentText.text.length());
    }

    // ---------------------------------------------------------------- import

    private void importBook() {
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"text/plain","text/*","application/octet-stream"});
        try { startActivityForResult(intent,REQUEST_IMPORT); }
        catch(Exception unavailable) { toast("没有可用的文件选择器"); }
    }

    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data) {
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode==REQUEST_SOURCE_FILE) { // separate code: never mixed up with the TXT import below
            if(resultCode==RESULT_OK&&data!=null&&data.getData()!=null) readSourceFile(data.getData());
            return;
        }
        if(requestCode!=REQUEST_IMPORT||resultCode!=RESULT_OK||data==null||data.getData()==null) return;
        Uri uri=data.getData();
        String name=displayName(uri);
        new Thread(() -> {
            Book added=null; TxtBook parsed=null; String failure=null;
            try {
                long size=sizeOf(uri);
                if(size>MAX_IMPORT_BYTES) {
                    failure="文件太大，暂时只支持 16MB 以内的 TXT";
                } else {
                    byte[] bytes=readBytes(uri);
                    if(bytes==null) failure="这个文件读不出来";
                    else if(bytes.length>MAX_IMPORT_BYTES) failure="文件太大，暂时只支持 16MB 以内的 TXT";
                    else if(!looksLikeText(bytes)) failure="这看起来不是文本文件，暂时只支持 TXT";
                    else {
                        added=store==null?null:store.add(name,bytes);
                        if(added==null) failure="导入失败，或者这本书已经在书架里了";
                        else parsed=TxtBook.parse(bytes,added.title);
                    }
                }
            } catch(Throwable trouble) {
                failure="导入失败";
            }
            Book resultBook=added; TxtBook resultText=parsed; String message=failure;
            runOnUiThread(() -> {
                if(isFinishing()||isDestroyed()) return;
                if(resultBook==null) { toast(message==null?"导入失败":message); return; }
                books=store.list();
                io.execute(()->store.touch(resultBook.id));
                // Never yank the book out from under an active reading session or an open shelf.
                if(!reading&&!shelfOpen&&resultText!=null) applyBook(resultBook,resultText);
                else refreshShelf();
                toast("已导入《"+resultBook.title+"》");
            });
        },"import-book").start();
    }

    // ---------------------------------------------------------------- 书源

    private void showSources() {
        if(sourceView!=null) return;
        if(store==null) { toast("书架还在准备，请稍后再试"); return; }
        View view=SourceUi.createView(this,palette.dark,this::closeSources,sourceListener);
        sourceView=view;
        // Added beside (not inside) the padded root: the Compose screen applies the system insets itself.
        addContentView(view,new FrameLayout.LayoutParams(-1,-1));
        root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    private void closeSources() {
        View view=sourceView;
        if(view==null) return;
        sourceView=null;
        SourceUi.close(view);
        if(view.getParent() instanceof ViewGroup) ((ViewGroup)view.getParent()).removeView(view);
        if(root!=null) root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    /** Re-reads the shelf rows after a web book was added or extended; never switches the open book. */
    private void refreshBooksAfterSource(long changedBookId) {
        BookStore source=store;
        if(source==null) return;
        List<Book> fresh=source.list();
        runOnUiThread(() -> {
            if(isFinishing()||isDestroyed()) return;
            if(!fresh.isEmpty()) books=fresh;
            if(changedBookId>0) {
                stats.remove(changedBookId);
                Book open=current;
                if(open!=null&&open.id==changedBookId) {
                    if(!reading&&!shelfOpen) reloadQuietly(changedBookId);
                    else currentText=null; // reading keeps its text; the next open re-reads the longer book
                }
            }
            refreshShelf();
        });
    }

    /** Home is showing the extended book: parse the new text off the main thread, then swap it in. */
    private void reloadQuietly(long bookId) {
        BookStore source=store;
        if(source==null) return;
        new Thread(() -> {
            Book fresh=null; TxtBook parsed=null;
            try {
                for(Book b:source.list()) if(b.id==bookId) fresh=b;
                if(fresh!=null) { byte[] bytes=source.read(fresh); if(bytes!=null) parsed=TxtBook.parse(bytes,fresh.title); }
            } catch(Throwable unreadable) { parsed=null; }
            Book latest=fresh; TxtBook text=parsed;
            runOnUiThread(() -> {
                if(isFinishing()||isDestroyed()) return;
                if(latest==null||text==null) { currentText=null; return; }
                if(current!=null&&current.id==bookId&&!reading&&!shelfOpen) applyBook(latest,text);
                else if(current!=null&&current.id==bookId) currentText=null;
            });
        },"source-reload").start();
    }

    private static String oneLine(String value) {
        return value==null?"":value.replaceAll("[\\r\\n]+"," ").trim();
    }

    /** Callbacks from the 书源 screen. onBookReady / onBookUpdate / hasBook run on a background thread. */
    private final SourceImportListener sourceListener=new SourceImportListener() {
        @Override public long onBookReady(NetBookImport book) {
            BookStore source=store;
            if(source==null) return -1;
            try {
                java.util.Set<Long> before=new java.util.HashSet<>();
                for(Book existing:source.list()) before.add(existing.id);
                String title=oneLine(book.title), author=oneLine(book.author);
                if(title.isEmpty()) title="未命名";
                // 书名/作者 header lines are read by TxtBook and removed from the reading text.
                String body="书名："+title+"\n"+(author.isEmpty()?"":"作者："+author+"\n")+"\n"+book.text;
                String safeName=title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","_");
                if(safeName.length()>60) safeName=safeName.substring(0,60);
                Book added=source.add(safeName+".txt",body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                if(added==null) return -1;
                // add() hands back the existing row for identical content: never link that to a source unasked.
                if(before.contains(added.id)) return SourceUi.DUPLICATE;
                refreshBooksAfterSource(-1);
                return added.id;
            } catch(Throwable failed) {
                return -1;
            }
        }
        @Override public boolean onBookUpdate(NetBookUpdate update) {
            BookStore source=store;
            if(source==null) return false;
            try {
                if(!source.appendNetworkText(update.bookId,update.text)) return false;
                refreshBooksAfterSource(update.bookId);
                return true;
            } catch(Throwable failed) {
                return false;
            }
        }
        @Override public boolean hasBook(long bookId) {
            BookStore source=store;
            return source!=null&&source.contains(bookId);
        }
        @Override public boolean supportsFilePicker() { return true; }
        @Override public void onPickSourceFile() { pickSourceFile(); }
    };

    private void pickSourceFile() {
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"application/json","text/plain","*/*"});
        try { startActivityForResult(intent,REQUEST_SOURCE_FILE); }
        catch(Exception unavailable) { toast("没有可用的文件选择器"); }
    }

    private void readSourceFile(Uri uri) {
        new Thread(() -> {
            String text=null; String failure=null;
            try(InputStream input=getContentResolver().openInputStream(uri)) {
                if(input==null) failure="这个文件读不出来";
                else {
                    ByteArrayOutputStream out=new ByteArrayOutputStream();
                    byte[] buffer=new byte[8192]; int count;
                    while((count=input.read(buffer))!=-1) {
                        out.write(buffer,0,count);
                        if(out.size()>MAX_SOURCE_FILE_BYTES) break;
                    }
                    if(out.size()>MAX_SOURCE_FILE_BYTES) failure="书源文件太大，最多支持 256KB";
                    else {
                        text=new String(out.toByteArray(),java.nio.charset.StandardCharsets.UTF_8);
                        if(!text.isEmpty()&&text.charAt(0)==(char)0xFEFF) text=text.substring(1);
                    }
                }
            } catch(Throwable trouble) {
                failure="这个文件读不出来";
            }
            String result=text, message=failure;
            runOnUiThread(() -> {
                if(isFinishing()||isDestroyed()) return;
                View view=sourceView;
                if(view==null) return; // the screen was closed while the file was read
                if(result==null) toast(message==null?"这个文件读不出来":message);
                else SourceUi.importJson(view,result);
            });
        },"source-file").start();
    }

    /** Size in bytes from the provider, or -1 when unknown. */
    private long sizeOf(Uri uri) {
        try(android.os.ParcelFileDescriptor descriptor=getContentResolver().openFileDescriptor(uri,"r")) {
            return descriptor==null?-1:descriptor.getStatSize();
        } catch(Throwable unknown) { return -1; }
    }

    /** Cheap check that keeps images, PDFs and other binaries from becoming garbled books. */
    private static boolean looksLikeText(byte[] data) {
        int sample=Math.min(data.length,4096), bad=0;
        for(int i=0;i<sample;i++) {
            int value=data[i]&0xff;
            if(value==0||value<0x09||(value>0x0d&&value<0x20)) bad++;
        }
        return sample>0&&bad*100<sample; // under 1% control bytes
    }

    private String displayName(Uri uri) {
        try(Cursor cursor=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)) {
            if(cursor!=null&&cursor.moveToFirst()) {
                int index=cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if(index>=0) {
                    String name=cursor.getString(index);
                    if(name!=null&&!name.isEmpty()) return name;
                }
            }
        } catch(Exception ignored) { }
        String fallback=uri.getLastPathSegment();
        return fallback==null?"未命名.txt":fallback;
    }

    private byte[] readBytes(Uri uri) {
        try(InputStream input=getContentResolver().openInputStream(uri)) {
            if(input==null) return null;
            ByteArrayOutputStream output=new ByteArrayOutputStream(262144);
            byte[] buffer=new byte[16_384];
            int count;
            while((count=input.read(buffer))!=-1) {
                output.write(buffer,0,count);
                if(output.size()>MAX_IMPORT_BYTES) return null; // never grow past the cap
            }
            return output.toByteArray();
        } catch(Throwable error) { return null; }
    }

    // ---------------------------------------------------------------- chrome

    private LinearLayout createNavigation() {
        LinearLayout nav=new LinearLayout(this);nav.setOrientation(LinearLayout.VERTICAL);nav.setGravity(Gravity.CENTER);
        GradientDrawable plate=new GradientDrawable();
        plate.setColor(palette.paper);plate.setCornerRadius(dp(26));
        plate.setStroke(dp(1),palette.hairline);nav.setBackground(plate);nav.setElevation(0);
        nav.addView(iconButton(false,"导入书籍"),new LinearLayout.LayoutParams(dp(52),dp(56)));
        View divider=new View(this);divider.setBackgroundColor(palette.hairline);
        nav.addView(divider,new LinearLayout.LayoutParams(dp(16),dp(1)));
        nav.addView(iconButton(true,"更多操作（后续开放）"),new LinearLayout.LayoutParams(dp(52),dp(56)));
        return nav;
    }
    private ImageButton iconButton(boolean more,String description) {
        ImageButton button=new ImageButton(this);button.setContentDescription(description);button.setImageDrawable(new Symbol(more,palette.ink));
        android.util.TypedValue value=new android.util.TypedValue();getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,value,true);
        button.setBackgroundResource(value.resourceId);button.setPadding(dp(14),dp(14),dp(14),dp(14));
        button.setOnClickListener(v->{
            v.animate().cancel();v.setScaleX(.94f);v.setScaleY(.94f);v.animate().scaleX(1).scaleY(1).setDuration(160).start();
            if(more) openSources(); else importBook();
        });return button;
    }
    private void placeNavigation() {
        FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)navigation.getLayoutParams();
        params.leftMargin=(int)scene.navX();params.topMargin=(int)scene.navY();navigation.setLayoutParams(params);
    }

    // ---------------------------------------------------------------- shelf

    private void openShelf() {
        if(shelfOpen||reading) return;
        shelfOpen=true;
        // Reopen on the group the user left. The open book is centred on its own shelf, wherever that is;
        // positions, times and groups come fresh from storage.
        focusedId=-1;
        refreshShelf(current==null?-1:current.id);
        reload(() -> { if(shelfOpen) refreshShelf(); });
        shelfLayer.setVisibility(View.VISIBLE);
        pager.setInteractive(true);
        shelfLayer.setAlpha(0f);shelfLayer.setTranslationY(dp(200));
        pager.onShown();
        shelfLayer.animate().alpha(1f).translationY(0).setDuration(300)
                .setInterpolator(new android.view.animation.OvershootInterpolator(.55f)).start();
        scene.animate().alpha(0f).translationY(-dp(60)).scaleX(.985f).scaleY(.985f)
                .setDuration(240).setInterpolator(ease)
                .withEndAction(() -> { if (shelfOpen) scene.setVisibility(View.INVISIBLE); }).start();
        navigation.animate().cancel();
        navigation.animate().alpha(0f).setDuration(160)
                .withEndAction(()->navigation.setVisibility(View.INVISIBLE)).start();
        scene.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        pagerView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    private void closeShelf() {
        if(!shelfOpen) return;
        shelfOpen=false;
        scene.setVisibility(View.VISIBLE);
        pager.setInteractive(false); // no taps while the shelf is sliding away
        chrome.setManaging(false);
        chrome.setChoosing(false);
        shelfLayer.animate().alpha(0f).translationY(dp(160)).setDuration(190)
                .setInterpolator(new android.view.animation.AccelerateInterpolator())
                .withEndAction(()->shelfLayer.setVisibility(View.GONE)).start();
        scene.animate().alpha(1f).translationY(0).scaleX(1f).scaleY(1f)
                .setDuration(240).setInterpolator(ease).start();
        navigation.animate().cancel();
        navigation.setVisibility(View.VISIBLE);
        navigation.animate().alpha(1f).setDuration(220).start();
        scene.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        pagerView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    @Override public void onOpen(long bookId) {
        Book target=findBook(bookId);
        if(target!=null) openBook(target,true);
    }
    @Override public void onClose() { closeShelf(); }

    // ---------------------------------------------------------------- home scene callbacks

    @Override public void onGrab() { stopAnimation(); }
    @Override public void onDrag(float progress) { if(!reading) setProgress(progress); }
    @Override public void onRelease(boolean open) { if(!reading) settle(open); }
    @Override public void onOpen() { if(!reading) settle(true); }
    @Override public void onShelf() { openShelf(); }

    private void setProgress(float progress) {
        scene.setProgress(progress);
        scene.setAlpha(1-Math.max(0,(progress-.65f)/.35f));
        navigation.setAlpha(Math.max(0,1-progress*2));
        navigation.setTranslationX(dp(12)*progress);
        reader.setVisibility(View.VISIBLE);reader.setAlpha(Math.max(0,(progress-.5f)/.5f));
        reader.setTranslationX(dp(12)*(1-progress));
        reader.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        reader.setEnabled(false);
        navigation.setVisibility(progress>.4f?View.INVISIBLE:View.VISIBLE);
    }
    private void settle(boolean open) {
        stopAnimation();
        float start=scene.getProgress(),end=open?1:0;
        if(Math.abs(start-end)<.001f) { reading=open;showCommittedState();return; }
        animation=ValueAnimator.ofFloat(start,end);
        animation.setDuration((long)(180+Math.abs(end-start)*240));
        animation.setInterpolator(ease);
        animation.addUpdateListener(a->setProgress((float)a.getAnimatedValue()));
        animation.addListener(new AnimatorListenerAdapter(){
            private boolean canceled;
            @Override public void onAnimationCancel(Animator a){canceled=true;}
            @Override public void onAnimationEnd(Animator a){
                if(!canceled){
                    reading=open;animation=null;showCommittedState();
                    if(reading) {
                        reader.requestFocus();
                        reader.announceForAccessibility("已打开"+scene.bookTitle());
                    }
                }
            }
        });
        animation.start();
    }
    private void showCommittedState() {
        if(shelfOpen) { // the shelf owns the surface: home, reader and chrome stay out of its way
            scene.setProgress(0);scene.setAlpha(0);scene.setVisibility(View.INVISIBLE);
            navigation.setVisibility(View.INVISIBLE);
            reader.setVisibility(View.INVISIBLE);reader.setEnabled(false);
            reader.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            scene.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            shelfLayer.setVisibility(View.VISIBLE);shelfLayer.setAlpha(1);shelfLayer.setTranslationY(0);
            pagerView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            applySystemUi();
            return;
        }
        scene.setProgress(reading?1:0);scene.setAlpha(1);scene.setTranslationY(0);scene.setVisibility(reading?View.GONE:View.VISIBLE);
        navigation.setAlpha(1);navigation.setTranslationX(0);navigation.setVisibility(reading?View.GONE:View.VISIBLE);
        reader.setVisibility(reading?View.VISIBLE:View.INVISIBLE);reader.setAlpha(1);reader.setTranslationX(0);reader.setEnabled(reading);
        reader.setImportantForAccessibility(reading?View.IMPORTANT_FOR_ACCESSIBILITY_AUTO:View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        scene.setImportantForAccessibility(reading?View.IMPORTANT_FOR_ACCESSIBILITY_NO:View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        shelfLayer.setVisibility(View.GONE);
        applySystemUi();
        updateSession();
    }
    private void stopAnimation(){if(animation!=null){ValueAnimator old=animation;animation=null;old.cancel();}}

    /** Reading is full screen: system bars disappear and come back with the home screen. */
    private void applySystemUi() {
        Window window=getWindow();
        View decor=window.getDecorView();
        if(reading) {
            if(Build.VERSION.SDK_INT>=30) {
                WindowInsetsController controller=window.getInsetsController();
                if(controller!=null) {
                    controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    controller.hide(WindowInsets.Type.systemBars());
                }
            } else {
                decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        |View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_FULLSCREEN
                        |View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            }
        } else {
            if(Build.VERSION.SDK_INT>=30) {
                WindowInsetsController controller=window.getInsetsController();
                if(controller!=null) controller.show(WindowInsets.Type.systemBars());
            }
            int flags=View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if(!palette.dark) {
                flags|=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if(Build.VERSION.SDK_INT>=26) flags|=View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
        }
        if(root!=null) root.requestApplyInsets();
    }

    // ---------------------------------------------------------------- lifecycle

    private void goBack(){
        if(sourceView!=null) { // the 书源 screen sits on top: pop its sub page, else close it
            if(!SourceUi.handleBack(sourceView)) closeSources();
            return;
        }
        if(shelfOpen&&chrome.getChoosing()) {
            chrome.setChoosing(false);
        } else if(shelfOpen&&chrome.getManaging()) {
            chrome.setManaging(false);
        } else if(reader!=null&&reader.handleControlsBack()) {
            return;
        } else if(scene!=null&&scene.isFlying()) {
            scene.cancelFly();
            reading=false;showCommittedState();
        } else if(reading||scene.getProgress()>0||animation!=null) {
            stopAnimation();scene.cancelGesture();reading=false;showCommittedState();refreshReadingFraction();
        } else if(shelfOpen) {
            closeShelf();
        } else finish();
    }
    @Override protected void onResume(){
        super.onResume();
        resumed=true;
        updateSession();
    }
    @Override protected void onPause(){
        super.onPause();
        resumed=false; // showCommittedState() below flushes the session, so background time is never counted
        stopAnimation();scene.cancelGesture();
        if(reading&&store!=null&&current!=null) {
            Book book=current; int offset=reader.getOffset();
            io.execute(()->store.savePosition(book.id,offset));
        }
        showCommittedState();
        refreshReadingFraction();
    }
    @Override public void onWindowFocusChanged(boolean hasFocus){
        super.onWindowFocusChanged(hasFocus);
        if(hasFocus&&reading) applySystemUi();
    }
    @Override protected void onSaveInstanceState(Bundle state){
        state.putBoolean(KEY_READING,reading);
        state.putBoolean(KEY_SHELF,shelfOpen);
        state.putLong(KEY_BOOK,current==null?-1:current.id);
        super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy(){
        if(groupBookManager!=null) { groupBookManager.close(); groupBookManager=null; }
        closeSources();
        flushSession();
        stopAnimation();
        super.onDestroy();
    }
    private int dp(float v){return Math.round(v*getResources().getDisplayMetrics().density);}
    private void toast(String message){Toast.makeText(this,message,Toast.LENGTH_SHORT).show();}

    private static final class Symbol extends Drawable {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);final boolean more;
        Symbol(boolean more,int color){this.more=more;paint.setColor(color);paint.setStrokeCap(Paint.Cap.ROUND);}
        @Override public void draw(Canvas c){Rect b=getBounds();float x=b.exactCenterX(),y=b.exactCenterY(),r=Math.min(b.width(),b.height());paint.setStrokeWidth(r*.075f);
            if(more){for(int i=-1;i<=1;i++)c.drawCircle(x+i*r*.28f,y,r*.065f,paint);}
            else {c.drawLine(x-r*.35f,y,x+r*.35f,y,paint);c.drawLine(x,y-r*.35f,x,y+r*.35f,paint);}}
        @Override public void setAlpha(int alpha){paint.setAlpha(alpha);}
        @Override public void setColorFilter(ColorFilter f){paint.setColorFilter(f);}
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
        @Override public int getIntrinsicWidth(){return 48;}
        @Override public int getIntrinsicHeight(){return 48;}
    }
}
