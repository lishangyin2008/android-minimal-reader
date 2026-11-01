package com.quietreader.app;

import android.animation.*;
import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

public final class MainActivity extends Activity implements HomeSceneView.Listener {
    private static final String BOOK_ASSET = "current_book.txt";
    private static final String KEY_READING = "reading";
    /** Parsed once per process: rotation must not re-read and re-parse the whole asset. */
    private static TxtBook cachedBook;
    private FrameLayout stage;
    private HomeSceneView scene;
    private ReaderView reader;
    private LinearLayout navigation;
    private Palette palette;
    private TxtBook book;
    private ReadingStore readingStore;
    private ValueAnimator animation;
    private boolean reading;
    private android.window.OnBackInvokedCallback backCallback;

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
        int flags=View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if(!palette.dark) { flags|=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR; if(Build.VERSION.SDK_INT>=26) flags|=View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR; }
        window.getDecorView().setSystemUiVisibility(flags);
        FrameLayout root=new FrameLayout(this); root.setBackgroundColor(palette.background);
        stage=new FrameLayout(this); root.addView(stage,new FrameLayout.LayoutParams(-1,-1));
        root.setOnApplyWindowInsetsListener((view,insets)->{
            int left,top,right,bottom;
            if(Build.VERSION.SDK_INT>=30) {
                android.graphics.Insets safe=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                left=safe.left;top=safe.top;right=safe.right;bottom=safe.bottom;
            } else { left=insets.getSystemWindowInsetLeft();top=insets.getSystemWindowInsetTop();right=insets.getSystemWindowInsetRight();bottom=insets.getSystemWindowInsetBottom(); }
            root.setPadding(left,top,right,bottom); return insets;
        });
        reader=new ReaderView(this,palette,(offset,fraction)->{
            if(readingStore!=null) readingStore.save(offset);
        });
        stage.addView(reader,new FrameLayout.LayoutParams(-1,-1));
        scene=new HomeSceneView(this,palette,this); stage.addView(scene,new FrameLayout.LayoutParams(-1,-1));
        navigation=createNavigation(); stage.addView(navigation,new FrameLayout.LayoutParams(dp(52),dp(128)));
        scene.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->placeNavigation());
        setContentView(root); root.requestApplyInsets();
        reading=saved!=null && saved.getBoolean(KEY_READING,false);
        showCommittedState();
        loadBook();
        if(Build.VERSION.SDK_INT>=33) {
            backCallback=()->goBack();
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,backCallback);
        }
    }

    private void loadBook() {
        if (cachedBook != null) { applyBook(cachedBook); return; }
        new Thread(() -> {
            try(InputStream input=getAssets().open(BOOK_ASSET);
                ByteArrayOutputStream output=new ByteArrayOutputStream(524288)) {
                byte[] buffer=new byte[16_384];
                int count;
                while((count=input.read(buffer))!=-1) output.write(buffer,0,count);
                TxtBook loaded=TxtBook.parse(output.toByteArray(),BOOK_ASSET);
                runOnUiThread(() -> {
                    if(isFinishing() || isDestroyed()) return;
                    cachedBook=loaded;
                    applyBook(loaded);
                });
            } catch(Exception error) {
                runOnUiThread(() -> {
                    if(isFinishing() || isDestroyed()) return;
                    applyBook(TxtBook.error("请确认本地书籍文件可用"));
                });
            }
        },"load-book").start();
    }

    private void applyBook(TxtBook loaded) {
        book=loaded;
        readingStore=new ReadingStore(this,loaded.text);
        scene.setBook(loaded);
        reader.setBook(loaded.title,loaded.text,readingStore.load(loaded.text.length()));
        refreshReadingFraction();
    }

    /** Home shows a quiet progress line, so it needs the same logical position the reader keeps. */
    private void refreshReadingFraction() {
        if(scene==null) return;
        scene.setReadingFraction(book==null||book.text.isEmpty()?0
                :(float)reader.getOffset()/book.text.length());
    }

    private LinearLayout createNavigation() {
        LinearLayout nav=new LinearLayout(this);nav.setOrientation(LinearLayout.VERTICAL);nav.setGravity(Gravity.CENTER);
        GradientDrawable glass=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{palette.glass,palette.dark?0xa52c322e:0x8cfaf9f2});
        glass.setCornerRadius(dp(30));glass.setStroke(dp(1),palette.rim);nav.setBackground(glass);nav.setElevation(dp(7));
        nav.addView(iconButton(false,"导入书籍（后续开放）"),new LinearLayout.LayoutParams(dp(52),dp(56)));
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
            Toast.makeText(this,more?"更多功能将在后续开放":"书籍导入将在后续开放",Toast.LENGTH_SHORT).show();
        });return button;
    }
    private void placeNavigation() {
        FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)navigation.getLayoutParams();
        params.leftMargin=(int)scene.navX();params.topMargin=(int)scene.navY();navigation.setLayoutParams(params);
    }

    @Override public void onGrab() { stopAnimation(); }
    @Override public void onDrag(float progress) { if(!reading) setProgress(progress); }
    @Override public void onRelease(boolean open) { if(!reading) settle(open); }
    @Override public void onOpen() { if(!reading) settle(true); }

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
        animation.setInterpolator(new PathInterpolator(.2f,.75f,.25f,1));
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
        scene.setProgress(reading?1:0);scene.setAlpha(1);scene.setVisibility(reading?View.GONE:View.VISIBLE);
        navigation.setAlpha(1);navigation.setTranslationX(0);navigation.setVisibility(reading?View.GONE:View.VISIBLE);
        reader.setVisibility(reading?View.VISIBLE:View.INVISIBLE);reader.setAlpha(1);reader.setTranslationX(0);reader.setEnabled(reading);
        reader.setImportantForAccessibility(reading?View.IMPORTANT_FOR_ACCESSIBILITY_AUTO:View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        scene.setImportantForAccessibility(reading?View.IMPORTANT_FOR_ACCESSIBILITY_NO:View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }
    private void stopAnimation(){if(animation!=null){ValueAnimator old=animation;animation=null;old.cancel();}}
    private void goBack(){
        if(reading || scene.getProgress()>0 || animation!=null){stopAnimation();scene.cancelGesture();reading=false;showCommittedState();refreshReadingFraction();}
        else finish();
    }
    @Override public void onBackPressed(){goBack();}
    @Override protected void onPause(){
        super.onPause();
        stopAnimation();scene.cancelGesture();
        if(reading&&readingStore!=null) readingStore.save(reader.getOffset());
        showCommittedState();
        refreshReadingFraction();
    }
    @Override protected void onSaveInstanceState(Bundle state){
        state.putBoolean(KEY_READING,reading);
        super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy(){
        stopAnimation();
        if(Build.VERSION.SDK_INT>=33&&backCallback!=null)getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        super.onDestroy();
    }
    private int dp(float v){return Math.round(v*getResources().getDisplayMetrics().density);}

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
