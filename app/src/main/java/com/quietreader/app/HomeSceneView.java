package com.quietreader.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;

/** Native scene: cached cover artwork, independent paper block and hinged cover. */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic scene requires palette and interaction owner.
final class HomeSceneView extends View {
    interface Listener { void onGrab(); void onDrag(float progress); void onRelease(boolean open); void onOpen(); void onShelf(); }
    /** Uniform physical spine depth in dp; no longer derived from the book's length. */
    private static final float HOME_SPINE_DEPTH_DP = 14f;
    /** Depth vector shared with the shelf: back edge recedes right and up. */
    private static final float DEPTH_X = .66f, DEPTH_Y = -.30f;
    private final Palette colors;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path path = new Path();
    private final Matrix matrix = new Matrix();
    private final float[] source = new float[8], target = new float[8];
    private final RectF book = new RectF(), page = new RectF(), temp = new RectF();
    private final OpenBookGesture gesture;
    private final Listener listener;
    private TxtBook bookData = new TxtBook("正在读取","本地 TXT","");
    private Bitmap artwork;
    private Shader atmosphere, coverShading;
    private VelocityTracker velocity;
    private int pointer = -1;
    private float progress;
    private float readingFraction;
    private float downX, downY;
    private boolean tracking;
    // "Pull the book out of the shelf" transition: a spine rect grows into the home cover.
    private final RectF flyFrom = new RectF();
    private boolean flying;
    private float flyT;
    private ValueAnimator flyAnim;
    private final float density;
    // Spine recession (positive px): the back edge sits at (-depthX, -depthY) from the hinge.
    private float depthX, depthY;
    private final Path spinePath = new Path();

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

    /** Cover rect. Landscape gives the book a left column and leaves the right half for text. */
    private void layoutBook(int w,int h) {
        float coverH, coverW, left, top;
        if(w>h) {
            coverH=Math.max(dp(120),h-dp(72));
            coverW=coverH/1.46f;
            left=dp(44);
            top=(h-coverH)*.5f;
        } else {
            coverH=Math.min(h*.57f,(w-dp(112))*1.46f);
            coverH=Math.max(dp(100),coverH);
            coverW=coverH/1.46f;
            left=(w-dp(68)-coverW)*.5f;
            top=Math.max(dp(26),h*.12f);
        }
        // Uniform spine depth: thickness is a property of the physical book, not of how much text it
        // holds, so home and shelf agree and every book reads as the same object.
        depthX=dp(HOME_SPINE_DEPTH_DP)*DEPTH_X; depthY=-dp(HOME_SPINE_DEPTH_DP)*DEPTH_Y;
        left+=w>h?depthX:depthX*.5f;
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
    void setReadingFraction(float value) { readingFraction=Math.max(0,Math.min(1,value)); invalidate(); }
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
        if(flying) { drawFlyingCover(c); return; }
        float settle=smooth(Math.min(1,progress/.88f));
        page.set(lerp(book.left,dp(22),settle),lerp(book.top,dp(18),settle),
                lerp(book.right,getWidth()-dp(22),settle),
                lerp(book.bottom,getHeight()-dp(18),settle));
        // The resting book's shadow comes from the spine silhouette; the page takes over as it opens.
        float pageShadow=Math.min(1,progress*4);
        int shadowBase=colors.dark?0x78000000:0x38665137;
        paint.setColor(colors.paper);
        if(pageShadow>0) paint.setShadowLayer(dp(18),dp(3),dp(17),
                (Math.round((shadowBase>>>24)*pageShadow)<<24)|(shadowBase&0xffffff));
        c.drawRoundRect(page,dp(4),dp(4),paint); paint.clearShadowLayer();
        if(progress>.08f) {
            int alpha=(int)(Math.min(1,progress*2)*130);
            paint.setColor((alpha<<24)|(colors.muted&0xffffff)); paint.setStrokeWidth(dp(1));
            for(int i=0;i<14;i++) {
                float y=page.top+dp(60)+i*dp(22);
                if(y<page.bottom-dp(20)) c.drawLine(page.left+dp(24),y,page.right-dp(i%4==3?70:24),y,paint);
            }
        }
        drawCover(c);
        if(progress<.8f) {
            c.saveLayerAlpha(0,0,getWidth(),getHeight(),(int)(255*(1-Math.min(1,progress*1.8f))));
            drawInformation(c); c.restore();
        }
    }

    /** Pulls the cover out of a shelf spine into the home position, then runs the caller's action. */
    void flyInFrom(android.graphics.RectF from,Runnable onEnd) {
        stopFly();
        if(from==null||from.isEmpty()) { if(onEnd!=null) onEnd.run(); return; }
        flyFrom.set(from);
        flying=true; flyT=0f;
        flyAnim=ValueAnimator.ofFloat(0f,1f);
        flyAnim.setDuration(430);
        flyAnim.setInterpolator(new PathInterpolator(.16f,.84f,.24f,1));
        flyAnim.addUpdateListener(a->{ flyT=(float)a.getAnimatedValue(); invalidate(); });
        flyAnim.addListener(new AnimatorListenerAdapter(){
            private boolean canceled;
            @Override public void onAnimationCancel(Animator a){canceled=true;}
            @Override public void onAnimationEnd(Animator a){
                flyAnim=null; flying=false;
                if(!canceled&&onEnd!=null) onEnd.run();
            }
        });
        flyAnim.start();
    }

    private void stopFly() {
        if(flyAnim!=null) { ValueAnimator old=flyAnim; flyAnim=null; old.cancel(); }
        flying=false;
    }

    /** True while the shelf-to-home flight is running. */
    boolean isFlying() { return flying; }

    /** Aborts the flight and hands the surface back to the normal home drawing. */
    void cancelFly() {
        stopFly();
        invalidate();
    }

    /** Draws the cover stretched between the shelf spine and its home rect, with a small arc and shadow. */
    private void drawFlyingCover(Canvas c) {
        float t=smooth(flyT);
        float arc=(float)Math.sin(t*Math.PI)*dp(30);
        temp.set(
                lerp(flyFrom.left,book.left,t),
                lerp(flyFrom.top,book.top,t)-arc,
                lerp(flyFrom.right,book.right,t),
                lerp(flyFrom.bottom,book.bottom,t)-arc);
        float radius=Math.min(temp.width(),temp.height())*.06f;
        path.reset(); path.addRoundRect(temp,radius,radius,Path.Direction.CW);
        paint.setColor(0x00000000);
        paint.setShadowLayer(dp(24),dp(2),dp(14),colors.dark?0x88000000:0x40665137);
        c.drawPath(path,paint); paint.clearShadowLayer();
        // The artwork stretches from a narrow spine into the full cover: the book sliding out of the shelf.
        c.save(); c.clipPath(path);
        source[0]=0; source[1]=0; source[2]=artwork.getWidth(); source[3]=0;
        source[4]=artwork.getWidth(); source[5]=artwork.getHeight(); source[6]=0; source[7]=artwork.getHeight();
        target[0]=temp.left; target[1]=temp.top; target[2]=temp.right; target[3]=temp.top;
        target[4]=temp.right; target[5]=temp.bottom; target[6]=temp.left; target[7]=temp.bottom;
        matrix.setPolyToPoly(source,0,target,0,4);
        c.concat(matrix);
        paint.setColor(Color.WHITE); c.drawBitmap(artwork,0,0,paint);
        c.restore();
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(1)); paint.setColor(0x66ffffff);
        c.drawRoundRect(temp,radius,radius,paint); paint.setStyle(Paint.Style.FILL);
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
        drawSpineBlock(c,remaining);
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

    /**
     * Left spine face, top edge and resting shadow. Every vertex derives from the cover's
     * {@code target} corners (hinge A/B, turned corners TR/BR) plus the depth vector, so spine,
     * top edge, hinge and shadow cannot drift apart. Depth foreshortens as the cover turns.
     */
    private void drawSpineBlock(Canvas c,float k) {
        float dx=depthX*k, dy=depthY*k;
        float ax=target[0], ay=target[1], bx=target[6], by=target[7];
        float trx=target[2], try_=target[3], brx=target[4], bry=target[5];
        // Silhouette shadow: back-top, front-top corner, turned corners, bottom, back-bottom.
        float fade=1-Math.min(1,progress*4);
        if(fade>0) {
            int base=colors.dark?0x78000000:0x38665137;
            spinePath.reset();
            spinePath.moveTo(ax-dx,ay-dy); spinePath.lineTo(trx-dx,try_-dy); spinePath.lineTo(trx,try_);
            spinePath.lineTo(brx,bry); spinePath.lineTo(bx,by); spinePath.lineTo(bx-dx,by-dy); spinePath.close();
            paint.setColor(colors.paper);
            paint.setShadowLayer(dp(18),dp(3),dp(17),(Math.round((base>>>24)*fade)<<24)|(base&0xffffff));
            c.drawPath(spinePath,paint); paint.clearShadowLayer();
        }
        int spine=blendColor(colors.ink,colors.paper,colors.dark?.62f:.74f);
        // Top edge: parallelogram sharing A and TR with the cover.
        spinePath.reset();
        spinePath.moveTo(ax-dx,ay-dy); spinePath.lineTo(trx-dx,try_-dy);
        spinePath.lineTo(trx,try_); spinePath.lineTo(ax,ay); spinePath.close();
        paint.setColor(blendColor(spine,0xffffffff,colors.dark?.08f:.30f));
        c.drawPath(spinePath,paint);
        // Spine face: shares the hinge edge A-B with the cover.
        spinePath.reset();
        spinePath.moveTo(ax-dx,ay-dy); spinePath.lineTo(ax,ay);
        spinePath.lineTo(bx,by); spinePath.lineTo(bx-dx,by-dy); spinePath.close();
        paint.setColor(spine);
        c.drawPath(spinePath,paint);
        // Dark hinge groove along A-B and a faint highlight along the back edge.
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(1));
        paint.setColor(0x33000000); c.drawLine(ax,ay,bx,by,paint);
        paint.setColor(colors.dark?0x14ffffff:0x40ffffff); c.drawLine(ax-dx,ay-dy,bx-dx,by-dy,paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private static int blendColor(int from,int to,float t) {
        int r=Math.round(((from>>16)&0xff)+(((to>>16)&0xff)-((from>>16)&0xff))*t);
        int g=Math.round(((from>>8)&0xff)+(((to>>8)&0xff)-((from>>8)&0xff))*t);
        int b=Math.round((from&0xff)+((to&0xff)-(from&0xff))*t);
        return 0xff000000|(r<<16)|(g<<8)|b;
    }

    private void drawInformation(Canvas c) {
        boolean wide=getWidth()>getHeight();
        float left=wide?book.right+dp(44):book.left+dp(14);
        float y=wide?book.top+dp(96):book.bottom+dp(40);
        float width=wide?getWidth()-left-dp(78):book.width()-dp(24);
        if(width<dp(120)) return; // split-screen sliver: a text column there would be unreadable, so draw none
        float space=getHeight()-y;
        boolean compact=space<dp(wide?200:190); // short screens keep the essentials and drop the quote
        paint.setColor(colors.ink); paint.setTypeface(Typeface.create("serif",Typeface.NORMAL));
        float titleSize=dp(wide?30:29), minTitle=dp(wide?18:19);
        paint.setTextSize(titleSize);
        while(titleSize>minTitle && paint.measureText(bookData.title)>width) {
            titleSize-=dp(1); paint.setTextSize(titleSize);
        }
        c.drawText(fit(bookData.title,width),left,y,paint);
        paint.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL)); paint.setTextSize(dp(wide?14:13)); paint.setColor(colors.muted);
        c.drawText(fit(bookData.author,width),left,y+dp(wide?34:(compact?24:29)),paint);
        // Quiet reading progress: a hairline track with a filled portion, no bar chrome.
        float barY=y+dp(wide?62:(compact?42:49)), barW=Math.min(width,Math.max(dp(40),wide?dp(300):width));
        float fraction=readingFraction;
        paint.setColor(colors.dark?0xff353e37:0xffdeddd3);
        temp.set(left,barY,left+barW,barY+dp(2)); c.drawRoundRect(temp,dp(1),dp(1),paint);
        paint.setColor(colors.ink);
        temp.set(left,barY,left+Math.max(dp(2),barW*fraction),barY+dp(2)); c.drawRoundRect(temp,dp(1),dp(1),paint);
        paint.setTextSize(dp(11)); paint.setColor(colors.muted);
        c.drawText((fraction>0?"已读 "+Math.round(fraction*100)+"%  ·  ":"")+bookData.readableChars+" 字",
                left,barY+dp(compact?16:22),paint);
        float quoteY=barY+dp(wide?74:(compact?40:58));
        if(compact) {
            if(quoteY+dp(16)<getHeight()) {
                paint.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL)); paint.setTextSize(dp(10));
                c.drawText(fit("←  左滑书封，开始阅读",width),left,quoteY,paint);
            }
        } else if(quoteY+dp(wide?50:54)<getHeight()) {
            paint.setTypeface(Typeface.create("serif",Typeface.NORMAL)); paint.setTextSize(dp(13));
            c.drawText(fit("“ 风经过窗边，日子慢了下来。 ”",width),left,quoteY,paint);
            paint.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL)); paint.setTextSize(dp(10));
            c.drawText(fit("←  左滑书封，开始阅读",width),left,quoteY+dp(wide?26:28),paint);
        }
    }

    /** Ellipsizes with the current paint so a long title or quote never runs under the capsule. */
    private String fit(String text,float width) {
        if(paint.measureText(text)<=width) return text;
        int count=paint.breakText(text,true,Math.max(dp(8),width-dp(12)),null);
        return text.substring(0,Math.max(1,Math.min(count,text.length())))+"…";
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
            float x=event.getX(),y=event.getY();
            boolean onSolid=x>=book.left-depthX && x<=book.right
                    && y>=book.top-depthY && y<=book.bottom;
            if(!onSolid) return false;
            listener.onGrab(); tracking=true; pointer=event.getPointerId(0);
            downX=event.getX(); downY=event.getY();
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
            float dx=event.getX(index)-downX, dy=event.getY(index)-downY;
            // One direction, one meaning: a deliberate upward swipe opens the shelf instead of the book.
            if(dy<-dp(64) && Math.abs(dy)>Math.abs(dx)*1.3f) {
                cancelGesture(); listener.onRelease(false); listener.onShelf(); return true;
            }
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
