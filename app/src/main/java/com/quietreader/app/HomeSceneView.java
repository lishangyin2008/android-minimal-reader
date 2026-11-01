package com.quietreader.app;

import android.content.Context;
import android.graphics.*;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;

/** Native scene: cached cover artwork, independent paper block and hinged cover. */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic scene requires palette and interaction owner.
final class HomeSceneView extends View {
    interface Listener { void onGrab(); void onDrag(float progress); void onRelease(boolean open); void onOpen(); }
    private final Palette colors;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path path = new Path(), spinePath = new Path();
    private final Matrix matrix = new Matrix();
    private final float[] source = new float[8], target = new float[8];
    private final RectF book = new RectF(), page = new RectF(), temp = new RectF(), spine = new RectF();
    private final OpenBookGesture gesture;
    private final Listener listener;
    private TxtBook bookData = new TxtBook("正在读取","本地 TXT","");
    private Bitmap artwork;
    private Shader atmosphere, coverShading;
    private VelocityTracker velocity;
    private int pointer = -1;
    private float progress;
    private boolean tracking;
    private final float density;

    HomeSceneView(Context context, Palette colors, Listener listener) {
        super(context); this.colors=colors; this.listener=listener;
        density=getResources().getDisplayMetrics().density;
        gesture=new OpenBookGesture(ViewConfiguration.get(context).getScaledTouchSlop());
        updateContentDescription();
        setClickable(true); setFocusable(true);
        if(android.os.Build.VERSION.SDK_INT<28) setLayerType(View.LAYER_TYPE_SOFTWARE,null);
    }

    float dp(float value) { return value*density; }
    float navX() { return getWidth()-dp(65); }
    float navY() { return Math.max(dp(32), book.top+dp(20)); }

    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh) {
        layoutBook(w,h);
        recreateArtwork();
        atmosphere=new RadialGradient(w*.34f,h*.26f,w,colors.dark?0xff30362e:0xfffffcf4,colors.background,Shader.TileMode.CLAMP);
        coverShading=new LinearGradient(0,0,artwork.getWidth()*.13f,0,new int[]{0x504a4439,0x05ffffff,0x28918b7a,0x00ffffff},new float[]{0,.32f,.55f,1},Shader.TileMode.CLAMP);
    }

    /** Cover rect, shifted right just enough to leave room for the spine band on its left. */
    private void layoutBook(int w,int h) {
        float thickness=dp(TxtBook.thicknessDp(bookData.readableChars));
        float coverH=Math.min(h*.57f,(w-dp(112))*1.46f);
        coverH=Math.max(dp(100),coverH);
        float coverW=coverH/1.46f;
        float left=(w-dp(68)-coverW)*.5f+thickness*.5f;
        float top=Math.max(dp(26),h*.12f);
        if(w>h) { top=dp(18); left=dp(42)+thickness*.5f; coverH=h-dp(80); coverW=coverH/1.46f; }
        left=Math.max(left,thickness+dp(6));
        book.set(left,top,left+coverW,top+coverH);
    }

    private void recreateArtwork() {
        if(book.isEmpty()) return;
        if(artwork!=null) artwork.recycle();
        int pixelWidth=Math.min(900,Math.max(300,(int)book.width()));
        artwork=Bitmap.createBitmap(pixelWidth,(int)(pixelWidth*1.4667f),Bitmap.Config.ARGB_8888);
        new CoverArt().draw(new Canvas(artwork),artwork.getWidth(),artwork.getHeight(),
                bookData.title,bookData.author);
    }

    void setProgress(float value) { progress=value; invalidate(); }
    float getProgress() { return progress; }
    String bookTitle() { return bookData.title; }
    void setBook(TxtBook source) {
        bookData=source;
        layoutBook(getWidth(),getHeight());
        recreateArtwork();
        updateContentDescription();
        requestLayout();
        invalidate();
    }
    void cancelGesture() {
        tracking=false; pointer=-1; gesture.cancel();
        if(velocity!=null) { velocity.recycle(); velocity=null; }
    }

    @Override protected void onDraw(Canvas c) {
        c.drawColor(colors.background);
        drawAtmosphere(c);
        float settle=smooth(Math.min(1,progress/.88f));
        float thickness=dp(TxtBook.thicknessDp(bookData.readableChars));
        page.set(lerp(book.left,dp(22),settle),lerp(book.top,dp(18),settle),
                lerp(book.right+thickness,getWidth()-dp(22),settle),
                lerp(book.bottom,getHeight()-dp(18),settle));
        // Paper block and grounded shadow remain underneath the turning cover.
        paint.setColor(colors.paper);
        paint.setShadowLayer(dp(18)+thickness*.32f,dp(3),dp(17),
                colors.dark?0x78000000:0x38665137);
        temp.set(page); temp.offset((thickness*.2f+dp(3))*(1-progress),dp(4)*(1-progress));
        c.drawRoundRect(temp,dp(5),dp(5),paint); paint.clearShadowLayer();
        paint.setColor(colors.paper); c.drawRoundRect(page,dp(4),dp(4),paint);
        // Page block on the right: only a couple of edge lines, a hint of paper rather than a countable stack.
        paint.setColor(colors.dark?0xff5b6158:0xffdad7c9); paint.setStrokeWidth(dp(.6f));
        int layers=thickness>dp(22)?3:2;
        for(int i=1;i<=layers;i++) {
            float edge=page.right-thickness+thickness*i/(layers+1f);
            c.drawLine(edge,page.top+dp(8),edge,page.bottom-dp(5),paint);
        }
        if(progress>.08f) {
            int alpha=(int)(Math.min(1,progress*2)*130);
            paint.setColor((alpha<<24)|(colors.muted&0xffffff)); paint.setStrokeWidth(dp(1));
            for(int i=0;i<14;i++) {
                float y=page.top+dp(60)+i*dp(22);
                if(y<page.bottom-dp(20)) c.drawLine(page.left+dp(24),y,page.right-dp(i%4==3?70:24),y,paint);
            }
        }
        drawSpine(c,thickness);
        drawCover(c);
        if(progress<.8f) {
            c.saveLayerAlpha(0,0,getWidth(),getHeight(),(int)(255*(1-Math.min(1,progress*1.8f))));
            drawInformation(c); c.restore();
        }
    }

    /** Rounded spine band on the left of the cover; its width is the book thickness in dp. */
    private void drawSpine(Canvas c,float thickness) {
        float fade=1-Math.min(1f,progress*2.4f);
        if(fade<=.01f || thickness<dp(2)) return;
        float left=book.left-thickness;
        float top=book.top+dp(3);
        float bottom=book.bottom-dp(4);
        spine.set(left,top,book.left,bottom);
        float radius=thickness*.46f;
        int base=colors.dark?0xff2b332d:0xffe8e2d2;
        paint.setShader(null); paint.setStyle(Paint.Style.FILL);
        paint.setColor((((int)(255*fade))<<24)|(base&0xffffff));
        paint.setShadowLayer(dp(16),dp(2),dp(11),colors.dark?0x78000000:0x3a5f4d37);
        c.drawRoundRect(spine,radius,radius,paint);
        paint.clearShadowLayer();
        // Cylindrical shading: darker at both edges, a soft highlight on the outer third.
        paint.setShader(new LinearGradient(spine.left,0,spine.right,0,
                new int[]{(int)(0x52*fade)<<24, 0, ((int)(0x24*fade)<<24)|0xffffff, (int)(0x3c*fade)<<24},
                new float[]{0f,.30f,.56f,1f},Shader.TileMode.CLAMP));
        spinePath.reset(); spinePath.addRoundRect(spine,radius,radius,Path.Direction.CW);
        c.save(); c.clipPath(spinePath); c.drawRect(spine,paint); c.restore();
        paint.setShader(null);
        // Crease where the spine meets the cover.
        paint.setStrokeWidth(dp(.9f));
        paint.setColor((int)(0x4a*fade)<<24);
        c.drawLine(book.left-dp(.5f),top+dp(2),book.left-dp(.5f),bottom-dp(2),paint);
        paint.setStrokeWidth(dp(.7f));
        paint.setColor((((int)(0x66*fade))<<24)|0xffffff);
        c.drawLine(book.left-dp(1.4f),top+dp(4),book.left-dp(1.4f),bottom-dp(4),paint);
    }

    private void drawCover(Canvas c) {
        float opening=Math.min(1,progress/0.9f);
        float remaining=(float)Math.cos(opening*Math.PI*.5f);
        if(remaining<.01f) return;
        float lift=(float)Math.sin(opening*Math.PI)*dp(18);
        float hingeX=book.left-progress*dp(12);
        float right=hingeX+book.width()*remaining;
        // Four corners share a hinge: continuous turn instead of sliding the whole page.
        source[0]=0; source[1]=0; source[2]=artwork.getWidth(); source[3]=0;
        source[4]=artwork.getWidth(); source[5]=artwork.getHeight(); source[6]=0; source[7]=artwork.getHeight();
        target[0]=hingeX; target[1]=book.top;
        target[2]=right; target[3]=book.top+dp(9)*(1-opening)-lift;
        target[4]=right; target[5]=book.bottom-dp(1)+lift;
        target[6]=hingeX; target[7]=book.bottom;
        matrix.setPolyToPoly(source,0,target,0,4);
        c.save(); c.concat(matrix);
        temp.set(0,0,artwork.getWidth(),artwork.getHeight());
        path.reset(); path.addRoundRect(temp,artwork.getWidth()*.023f,artwork.getWidth()*.023f,Path.Direction.CW);
        c.clipPath(path); paint.setColor(Color.WHITE); c.drawBitmap(artwork,0,0,paint);
        float w=artwork.getWidth();
        paint.setShader(coverShading);
        c.drawRect(temp,paint); paint.setShader(null);
        if(opening>0) { paint.setColor(((int)(opening*95)<<24)|0x19231d); c.drawRect(temp,paint); }
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.5f); paint.setColor(0x90ffffff);
        c.drawRoundRect(temp,w*.023f,w*.023f,paint); paint.setStyle(Paint.Style.FILL); c.restore();
    }

    private void drawInformation(Canvas c) {
        float left=book.left+dp(14), y=book.bottom+dp(40), width=book.width()-dp(24);
        boolean wide=getWidth()>getHeight();
        if(wide) { left=book.right+dp(36); y=book.top+dp(85); width=getWidth()-left-dp(90); }
        paint.setColor(colors.ink); paint.setTypeface(Typeface.create("serif",Typeface.NORMAL));
        float titleSize=dp(wide?25:29);
        paint.setTextSize(titleSize);
        while(titleSize>dp(19) && paint.measureText(bookData.title)>width) {
            titleSize-=dp(1); paint.setTextSize(titleSize);
        }
        c.drawText(bookData.title,left,y,paint);
        paint.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL)); paint.setTextSize(dp(13)); paint.setColor(colors.muted);
        c.drawText(bookData.author,left,y+dp(29),paint);
        paint.setColor(colors.dark?0xff353e37:0xffdeddd3); temp.set(left,y+dp(49),left+Math.max(dp(45),width),y+dp(51)); c.drawRoundRect(temp,dp(1),dp(1),paint);
        paint.setColor(colors.ink); c.drawCircle(left+dp(2),y+dp(50),dp(2),paint);
        paint.setTextSize(dp(11)); paint.setColor(colors.muted);
        c.drawText("本地 TXT  /  " + bookData.readableChars + " 字",left,y+dp(74),paint);
        if(y+dp(135)<getHeight()) {
            paint.setTypeface(Typeface.create("serif",Typeface.NORMAL)); paint.setTextSize(dp(13));
            c.drawText("“ 风经过窗边，日子慢了下来。 ”",left,y+dp(116),paint);
            paint.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL)); paint.setTextSize(dp(10));
            c.drawText("←  左滑书封，开始阅读",left,y+dp(145),paint);
        }
    }

    private void drawAtmosphere(Canvas c) {
        paint.setShader(atmosphere);
        c.drawRect(0,0,getWidth(),getHeight(),paint); paint.setShader(null);
        // Faint out-of-focus leaf silhouettes: cached-free lightweight geometry.
        paint.setColor(colors.dark?0x063b5340:0x06666f51);
        for(int i=0;i<9;i++) {
            c.save(); c.translate(dp(-14+i*11),dp(15+i*19)); c.rotate(-36+i*9);
            temp.set(-dp(8),-dp(23),dp(8),dp(23)); c.drawOval(temp,paint); c.restore();
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // Touch is swipe-only; ACTION_CLICK is provided through performClick for accessibility.
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN) {
            if(!book.contains(event.getX(),event.getY()) && !spine.contains(event.getX(),event.getY())) return false;
            listener.onGrab(); tracking=true; pointer=event.getPointerId(0);
            gesture.begin(event.getX(),event.getY(),book.width(),progress);
            velocity=VelocityTracker.obtain(); velocity.addMovement(event);
            return true;
        }
        if(!tracking) return false;
        if(action==MotionEvent.ACTION_POINTER_DOWN || action==MotionEvent.ACTION_CANCEL) {
            cancelGesture(); listener.onRelease(false); return true;
        }
        int index=event.findPointerIndex(pointer);
        if(index<0) { cancelGesture(); listener.onRelease(false); return true; }
        velocity.addMovement(event);
        if(action==MotionEvent.ACTION_MOVE) {
            float p=gesture.move(event.getX(index),event.getY(index));
            if(gesture.isHorizontal()) listener.onDrag(p);
            return true;
        }
        if(action==MotionEvent.ACTION_UP) {
            velocity.computeCurrentVelocity(1000);
            boolean open=gesture.release(velocity.getXVelocity(pointer)/density);
            cancelGesture(); listener.onRelease(open); return true;
        }
        return true;
    }

    @Override public boolean performClick() { super.performClick(); listener.onOpen(); return true; }
    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info); info.setClassName("android.widget.Button");
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_CLICK,"打开" + bookData.title));
    }
    @Override protected void onDetachedFromWindow() {
        cancelGesture(); super.onDetachedFromWindow();
    }
    private static float lerp(float a,float b,float t) { return a+(b-a)*t; }
    private static float smooth(float t) { return t*t*(3-2*t); }
    private void updateContentDescription() {
        setContentDescription(bookData.title+"，"+bookData.author
                +"。左滑书封开始阅读；使用辅助功能时双击打开。");
    }
}
