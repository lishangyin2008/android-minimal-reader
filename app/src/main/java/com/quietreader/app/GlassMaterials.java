package com.quietreader.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

/** Crystal bevel surrounding an opaque, quiet milk-glass reading surface. */
final class GlassMaterials {
    private GlassMaterials() { }

    static FrameLayout panel(Context context, View backdrop, Palette palette) {
        return new CrystalSurface(context, backdrop, palette, false);
    }

    static FrameLayout button(Context context, View backdrop, Palette palette) {
        return new CrystalSurface(context, backdrop, palette, true);
    }

    /**
     * The rounded-box normal is derived from the SDF geometry in QWEA0's MIT
     * GlassLensRenderer (see third_party/licenses). Refraction is confined to
     * the decorative bevel. The core has no backdrop contribution whatsoever.
     */
    @android.annotation.TargetApi(33)
    private static final class CrystalSurface extends FrameLayout {
        private static final String SOURCE = """
            uniform shader content;
            uniform float2 size;
            uniform float radius;
            uniform float bevel;
            uniform float density;

            uniform float2 touch;
            uniform float touchAmount;
            uniform float3 milk;
            float sdf(float2 p) {
                float2 q = abs(p-size*0.5)-size*0.5+radius;
                return length(max(q,float2(0.0)))+min(max(q.x,q.y),0.0)-radius;
            }
            float3 soft(float2 p) {
                float r=3.5*density;
                float3 c=float3(content.eval(p).rgb)*0.28;
                c+=float3(content.eval(p+float2(r,0)).rgb)*0.12;
                c+=float3(content.eval(p-float2(r,0)).rgb)*0.12;
                c+=float3(content.eval(p+float2(0,r)).rgb)*0.12;
                c+=float3(content.eval(p-float2(0,r)).rgb)*0.12;
                c+=float3(content.eval(p+float2(r,r)).rgb)*0.06;
                c+=float3(content.eval(p-float2(r,r)).rgb)*0.06;
                c+=float3(content.eval(p+float2(r,-r)).rgb)*0.06;
                c+=float3(content.eval(p+float2(-r,r)).rgb)*0.06;
                return c;
            }
            half4 main(float2 p) {
                float d=sdf(p);
                float coverage=clamp(0.5-d,0.0,1.0);
                float depth=max(-d,0.0);
                float sheen=(1.0-p.y/max(size.y,1.0))*0.025;
                float3 core=milk+float3(sheen);
                if (depth>=bevel) return half4(half3(clamp(core,0.0,1.0)),1.0);
                float2 n=float2(sdf(p+float2(1,0))-sdf(p-float2(1,0)),
                                sdf(p+float2(0,1))-sdf(p-float2(0,1)));
                n/=max(length(n),0.001);
                float t=clamp(depth/bevel,0.0,1.0);
                float bend=pow(1.0-t,2.0)*bevel*0.85;
                float2 at=clamp(p-n*bend,float2(0.5),size-float2(0.5));
                float3 rim=mix(soft(at),milk,0.66);
                float facing=dot(n,normalize(float2(-0.6,-0.8)));
                float shoulder=sin(t*3.14159265);
                rim+=float3(0.14,0.16,0.17)*max(facing,0.0)*shoulder;
                rim-=float3(0.085)*max(-facing,0.0)*shoulder;
                float center=smoothstep(0.48,1.0,t);
                float3 col=mix(rim,core,center);
                float edge=exp(-pow((depth-0.8*density)/(0.65*density),2.0));
                col+=float3(0.20)*(0.35+0.65*max(facing,0.0))*edge;
                float inner=exp(-pow((depth-bevel*0.82)/(0.7*density),2.0));
                col-=float3(0.032)*inner;
                float glint=exp(-length(p-touch)/(55.0*density))*touchAmount;
                col+=float3(glint*0.17)*(1.0-center);
                return half4(half3(clamp(col,0.0,1.0))*half(coverage),half(coverage));
            }
            """;
        private final View backdrop;
        private final Palette palette;
        private final boolean button;
        private final float density;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RuntimeShader shader = new RuntimeShader(SOURCE);
        private final int[] sourceLocation = new int[2];
        private final int[] location = new int[2];
        private Bitmap snapshot;
        private int lastX = Integer.MIN_VALUE, lastY = Integer.MIN_VALUE;
        private ViewTreeObserver observedTree;
        private final Runnable capture = this::captureBackdrop;
        private final Runnable releaseLight = () -> {
            shader.setFloatUniform("touchAmount", 0f);
            invalidate();
        };
        private final ViewTreeObserver.OnPreDrawListener observer = () -> {
            getLocationInWindow(location);
            if (location[0] != lastX || location[1] != lastY) {
                lastX = location[0]; lastY = location[1];
                // Coalesce position changes during a sheet morph; never allocate per frame.
                removeCallbacks(capture);
                postDelayed(capture, 90);
            }
            return true;
        };

        CrystalSurface(Context context, View backdrop, Palette palette, boolean button) {
            super(context);
            this.backdrop = backdrop;
            this.palette = palette;
            this.button = button;
            density = getResources().getDisplayMetrics().density;
            setWillNotDraw(false);
            int milk = palette.dark ? (button ? 0xff39423e : 0xff28322e)
                    : (button ? 0xfff2f4ef : 0xfff7f8f3);
            GradientDrawable base = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{milk, milk});
            base.setCornerRadius((button ? 20 : 32) * density);
            setBackground(base); // Opaque even before the first captured frame.
            setClipToOutline(true);
            setElevation((button ? 2 : 14) * density);
            setOutlineAmbientShadowColor(palette.dark ? 0x90000000 : 0x60434f4a);
            setOutlineSpotShadowColor(palette.dark ? 0xb0000000 : 0x70434f4a);
            shader.setFloatUniform("density", density);

            shader.setFloatUniform("milk", Color.red(milk)/255f, Color.green(milk)/255f, Color.blue(milk)/255f);
            shader.setFloatUniform("touch", 0f, 0f);
            shader.setFloatUniform("touchAmount", 0f);
            paint.setShader(shader);
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w,h,ow,oh);
            if (w <= 0 || h <= 0) return;
            shader.setFloatUniform("size", (float)w, (float)h);
            shader.setFloatUniform("radius", Math.min((button ? 20 : 32)*density, Math.min(w,h)/2f));
            shader.setFloatUniform("bevel", (button ? 4.5f : 9f)*density);
            removeCallbacks(capture);
            postDelayed(capture, snapshot == null ? 0 : 90);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            observedTree = getViewTreeObserver();
            observedTree.addOnPreDrawListener(observer);
            removeCallbacks(capture);
            post(capture);
        }

        private void captureBackdrop() {
            if (!isAttachedToWindow() || getWidth() <= 0 || getHeight() <= 0) return;
            // Deliberately sample only the supplied reader, never the overlay or its children.
            // Quarter resolution removes text detail before the shader's soft rim sampling.
            int w = Math.max(1, (getWidth()+3)/4), h = Math.max(1, (getHeight()+3)/4);
            if (snapshot == null || snapshot.getWidth() != w || snapshot.getHeight() != h)
                snapshot = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(snapshot);
            canvas.drawColor(palette.paper);
            backdrop.getLocationInWindow(sourceLocation);
            getLocationInWindow(location);
            canvas.scale(w/(float)getWidth(),h/(float)getHeight());
            canvas.translate(sourceLocation[0]-location[0],sourceLocation[1]-location[1]);
            backdrop.draw(canvas);
            BitmapShader sampled = new BitmapShader(snapshot,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
            sampled.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            Matrix scale = new Matrix();
            scale.setScale(getWidth()/(float)w,getHeight()/(float)h);
            sampled.setLocalMatrix(scale);
            shader.setInputShader("content",sampled);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (snapshot != null && canvas.isHardwareAccelerated())
                canvas.drawRect(0,0,getWidth(),getHeight(),paint);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN || event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                removeCallbacks(releaseLight);
                shader.setFloatUniform("touch",event.getX(),event.getY());
                shader.setFloatUniform("touchAmount",1f);
                invalidate();
            } else if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                postDelayed(releaseLight,100);
            }
            return super.dispatchTouchEvent(event);
        }

        @Override protected void onDetachedFromWindow() {
            if (observedTree != null && observedTree.isAlive()) observedTree.removeOnPreDrawListener(observer);
            observedTree = null;
            removeCallbacks(capture);
            removeCallbacks(releaseLight);
            // BitmapShader may still be referenced by RenderThread; let GC release it safely.
            shader.setInputShader("content", new LinearGradient(0,0,1,1,
                    palette.paper,palette.paper,Shader.TileMode.CLAMP));
            snapshot = null;
            lastX = lastY = Integer.MIN_VALUE;
            shader.setFloatUniform("touchAmount",0f);
            super.onDetachedFromWindow();
        }
    }
}
