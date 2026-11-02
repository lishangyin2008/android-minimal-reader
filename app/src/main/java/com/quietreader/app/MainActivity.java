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

public final class MainActivity extends Activity implements HomeSceneView.Listener, ShelfView.Listener {
    private static final String KEY_READING = "reading";
    private static final String KEY_SHELF = "shelf";
    private static final String KEY_BOOK = "book_id";
    private static final int REQUEST_IMPORT = 1001;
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

    private FrameLayout root, stage;
    private HomeSceneView scene;
    private ShelfView shelf;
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
    private android.window.OnBackInvokedCallback backCallback;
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
        shelf=new ShelfView(this,palette,this);
        shelf.setVisibility(View.GONE);
        stage.addView(shelf,new FrameLayout.LayoutParams(-1,-1));
        navigation=createNavigation(); stage.addView(navigation,new FrameLayout.LayoutParams(dp(52),dp(128)));
        scene.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->placeNavigation());
        setContentView(root); root.requestApplyInsets();
        reading=saved!=null&&saved.getBoolean(KEY_READING,false);
        shelfOpen=false;
        restoreShelf=saved!=null&&saved.getBoolean(KEY_SHELF,false);
        restoreBookId=saved==null?-1:saved.getLong(KEY_BOOK,-1);
        showCommittedState();
        loadLibrary();
        if(Build.VERSION.SDK_INT>=33) {
            backCallback=()->goBack();
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,backCallback);
        }
    }

    // ---------------------------------------------------------------- library

    private void loadLibrary() {
        new Thread(() -> {
            BookStore created=null;
            List<Book> list=new ArrayList<>();
            Book first=null;
            TxtBook text=TxtBook.error("请确认本地书籍文件可用");
            try {
                created=new BookStore(this);
                created.seedFromAssets(SEED_BOOKS);
                list=created.list();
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
            runOnUiThread(() -> {
                if(isFinishing()||isDestroyed()) return;
                store=opened; books=catalogue;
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
        shelf.setBooks(books,book==null?-1:book.id);
        refreshReadingFraction();
    }

    private Book findBook(long id) {
        for(Book book:books) if(book.id==id) return book;
        return null;
    }

    private void openBook(Book target,boolean thenRead) {
        pendingBookId=target.id;
        // Remember where the spine sat on screen so the cover can be pulled out of the shelf.
        android.graphics.RectF flyFrom=shelfOpen&&shelf!=null?shelf.spineBounds(target.id):null;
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
                else shelf.setBooks(books,current==null?-1:current.id);
                toast("已导入《"+resultBook.title+"》");
            });
        },"import-book").start();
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
        GradientDrawable glass=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{palette.glass,palette.dark?0xa52c322e:0x8cfaf9f2});
        glass.setCornerRadius(dp(30));glass.setStroke(dp(1),palette.rim);nav.setBackground(glass);nav.setElevation(dp(7));
        nav.addView(iconButton(false,"导入书籍"),new LinearLayout.LayoutParams(dp(52),dp(56)));
        View divider=new View(this);divider.setBackgroundColor(palette.dark?0x185a685d:0x187d8478);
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
            if(more) toast("更多功能将在后续开放"); else importBook();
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
        shelf.setVisibility(View.VISIBLE);
        shelf.setEnabled(true);
        shelf.setAlpha(0f);shelf.setTranslationY(dp(200));
        shelf.onShown();
        shelf.animate().alpha(1f).translationY(0).setDuration(300)
                .setInterpolator(new android.view.animation.OvershootInterpolator(.55f)).start();
        scene.animate().alpha(0f).translationY(-dp(60)).scaleX(.985f).scaleY(.985f)
                .setDuration(240).setInterpolator(ease).start();
        navigation.animate().cancel();
        navigation.animate().alpha(0f).setDuration(160)
                .withEndAction(()->navigation.setVisibility(View.INVISIBLE)).start();
        scene.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        shelf.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    private void closeShelf() {
        if(!shelfOpen) return;
        shelfOpen=false;
        shelf.setEnabled(false); // no taps while the shelf is sliding away
        shelf.animate().alpha(0f).translationY(dp(160)).setDuration(190)
                .setInterpolator(new android.view.animation.AccelerateInterpolator())
                .withEndAction(()->shelf.setVisibility(View.GONE)).start();
        scene.animate().alpha(1f).translationY(0).scaleX(1f).scaleY(1f)
                .setDuration(240).setInterpolator(ease).start();
        navigation.animate().cancel();
        navigation.setVisibility(View.VISIBLE);
        navigation.animate().alpha(1f).setDuration(220).start();
        scene.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        shelf.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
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
            shelf.setVisibility(View.VISIBLE);shelf.setAlpha(1);shelf.setTranslationY(0);
            shelf.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            applySystemUi();
            return;
        }
        scene.setProgress(reading?1:0);scene.setAlpha(1);scene.setTranslationY(0);scene.setVisibility(reading?View.GONE:View.VISIBLE);
        navigation.setAlpha(1);navigation.setTranslationX(0);navigation.setVisibility(reading?View.GONE:View.VISIBLE);
        reader.setVisibility(reading?View.VISIBLE:View.INVISIBLE);reader.setAlpha(1);reader.setTranslationX(0);reader.setEnabled(reading);
        reader.setImportantForAccessibility(reading?View.IMPORTANT_FOR_ACCESSIBILITY_AUTO:View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        scene.setImportantForAccessibility(reading?View.IMPORTANT_FOR_ACCESSIBILITY_NO:View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        shelf.setVisibility(View.GONE);
        applySystemUi();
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
        if(reader!=null&&reader.handleControlsBack()) {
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
    @Override public void onBackPressed(){goBack();}
    @Override protected void onPause(){
        super.onPause();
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
        stopAnimation();
        if(Build.VERSION.SDK_INT>=33&&backCallback!=null)getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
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
