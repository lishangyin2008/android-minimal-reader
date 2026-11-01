package com.quietreader.app;

/** Pure gesture policy. Coordinates are pixels; release velocity is dp per second. */
public final class OpenBookGesture {
    private final float slop;
    private float startX,startY,travel,span,progress,initial;
    private int direction;
    private boolean active;
    public OpenBookGesture(float touchSlop) { slop=touchSlop; }
    public void begin(float x,float y,float width) { begin(x,y,width,0); }
    public void begin(float x,float y,float width,float initialProgress) {
        startX=x; startY=y; span=Math.max(1,width*.8f); initial=initialProgress;
        progress=initial; travel=0; direction=0; active=true;
    }
    public float move(float x,float y) {
        if(!active) return progress;
        float dx=x-startX,dy=y-startY;
        if(direction==0 && Math.max(Math.abs(dx),Math.abs(dy))>slop) {
            if(Math.abs(dx)>Math.abs(dy)*1.3f) direction=1;
            else if(Math.abs(dy)>Math.abs(dx)*1.3f) direction=2;
        }
        travel=-dx;
        if(direction==1) progress=Math.max(0,Math.min(1,initial+travel/span));
        return progress;
    }
    public boolean isHorizontal() { return direction==1; }
    public boolean isVertical() { return direction==2; }
    public float getProgress() { return progress; }
    public boolean release(float velocityX) {
        if(!active) return false;
        active=false;
        return direction==1 && velocityX<=700 &&
                (progress>=.42f || (velocityX < -700 && travel>slop*2));
    }
    public void cancel() { active=false; direction=0; progress=0; }
}
