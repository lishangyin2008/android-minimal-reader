package com.quietreader.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.widget.SeekBar;

/** Custom crystal thumb and recessed rail, retaining SeekBar keyboard/TalkBack behaviour. */
final class GlassSlider extends SeekBar {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final boolean dark;

    GlassSlider(Context context, Palette palette) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        dark = palette.dark;
        setBackground(null);
        setProgressDrawable(null);
        GradientDrawable invisibleThumb = new GradientDrawable();
        invisibleThumb.setColor(0x00000000);
        invisibleThumb.setSize(Math.round(28*density), Math.round(28*density));
        setThumb(invisibleThumb);
        setPadding(Math.round(16*density), 0, Math.round(16*density), 0);
        setSplitTrack(false);
        setMinimumHeight(Math.round(48*density));
    }

    @Override protected synchronized void onDraw(Canvas canvas) {
        float left = getPaddingLeft(), right = getWidth()-getPaddingRight();
        float y = getHeight()/2f, r = 3*density;
        float fraction = getMax() > 0 ? (float)getProgress()/getMax() : 0;
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        float x = rtl ? right-(right-left)*fraction : left+(right-left)*fraction;
        paint.setShader(null); paint.setColor(dark ? 0xff404c48 : 0xffdce1dc);
        canvas.drawRoundRect(left, y-r, right, y+r, r, r, paint);
        paint.setColor(dark ? 0xffa3d3bd : 0xff547665);
        canvas.drawRoundRect(rtl ? x : left, y-r, rtl ? right : x, y+r, r, r, paint);
        float radius = (isPressed() ? 13 : 11)*density;
        paint.setColor(0x1c182d23);
        canvas.drawCircle(x, y+2*density, radius+2*density, paint);
        paint.setShader(new LinearGradient(x-radius,y-radius,x+radius,y+radius,
                dark ? new int[]{0xffedf9f1,0xff9eb9aa,0xffd9eee3}
                        : new int[]{0xffffffff,0xffe7eee8,0xffffffff}, null, Shader.TileMode.CLAMP));
        canvas.drawCircle(x,y,radius,paint);
        paint.setShader(null); paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(density); paint.setColor(dark ? 0xffd3e9dd : 0xffffffff);
        canvas.drawCircle(x,y,radius-density/2,paint);
        paint.setStyle(Paint.Style.FILL); paint.setColor(dark ? 0xff5f7c6d : 0xff789483);
        canvas.drawCircle(x,y,2*density,paint);
    }
}
