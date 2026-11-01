package com.quietreader.app;

import android.graphics.*;
import java.util.Random;

/** Original, deterministic vector artwork. No third-party cover or embedded font. */
final class CoverArt {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Random random = new Random(28);

    void draw(Canvas c, float width, float height, String title, String author) {
        c.save();
        c.scale(width / 300f, height / 440f);
        p.setShader(new LinearGradient(0, 0, 300, 440,
                new int[]{0xfff2ede2, 0xfffaf6ec, 0xffe9e4d8}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, 300, 440, p); p.setShader(null);
        // Misty mountains, drawn back to front; deliberately quiet at title height.
        mountain(c, 280, 0xffd9ddda, 18, 22);
        mountain(c, 316, 0xffc7cfcb, 29, 34);
        mountain(c, 356, 0xffa8b9b4, 48, 40);
        mountain(c, 403, 0xff7e9790, 36, 38);
        p.setShader(new LinearGradient(0, 300, 0, 430, 0x00f5f0e5, 0xb0f5f0e5, Shader.TileMode.CLAMP));
        c.drawRect(0, 290, 300, 440, p); p.setShader(null);
        p.setColor(0xffdba69a); c.drawCircle(224, 274, 10, p);
        p.setColor(0x45f5eee1); c.drawCircle(220, 270, 12, p);

        // Pavilion and stone terrace occupy only the lower-left corner.
        p.setColor(0xffb8b4a8); c.drawRect(0, 330, 80, 411, p);
        p.setColor(0xff777b70); c.drawRect(6, 330, 12, 410, p); c.drawRect(66, 330, 73, 410, p);
        p.setColor(0xffa5a99c); c.drawRect(20, 344, 57, 397, p);
        p.setColor(0xff737c73); p.setStrokeWidth(1.2f);
        for (int i = 0; i < 5; i++) c.drawLine(23 + i * 7, 345, 23 + i * 7, 396, p);
        for (int i = 0; i < 5; i++) c.drawLine(20, 348 + i * 11, 57, 348 + i * 11, p);
        path.reset(); path.moveTo(-12, 319); path.quadTo(28, 324, 64, 299);
        path.quadTo(73, 319, 99, 328); path.lineTo(91, 334); path.quadTo(54, 324, -12, 337); path.close();
        p.setColor(0xff475b53); c.drawPath(path, p);
        p.setColor(0xffd4cfc0); c.drawRect(0, 407, 123, 420, p);
        p.setColor(0xff89958b); c.drawRect(0, 420, 117, 440, p);
        p.setColor(0xffc0c6ba); p.setStrokeWidth(1);
        c.drawLine(0, 430, 116, 430, p);
        for (int i=0; i<5; i++) c.drawLine(i*25, 420, i*25+8, 440, p);
        // A small seated cat, not a photographic asset.
        p.setColor(0xff747a6e); c.drawOval(84, 384, 98, 408, p); c.drawCircle(90, 381, 7, p);
        path.reset(); path.moveTo(84, 379); path.lineTo(84, 370); path.lineTo(89, 377);
        path.lineTo(95, 371); path.lineTo(97, 382); path.close(); c.drawPath(path,p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3); p.setStrokeCap(Paint.Cap.ROUND);
        path.reset(); path.moveTo(96, 404); path.cubicTo(115, 411, 113, 397, 105, 400); c.drawPath(path,p);
        p.setStyle(Paint.Style.FILL);

        // Ink branches and scattered five-petal blossoms.
        p.setColor(0xff667064); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.3f);
        path.reset(); path.moveTo(-6, 12); path.cubicTo(40, 38, 34, 84, 105, 112);
        path.moveTo(28, 41); path.cubicTo(76, 45, 100, 18, 147, 29);
        path.moveTo(50, 79); path.cubicTo(28, 106, 20, 129, 6, 159);
        path.moveTo(87, 105); path.quadTo(107, 140, 151, 150); c.drawPath(path,p);
        p.setStyle(Paint.Style.FILL); random.setSeed(28);
        for(int i=0;i<70;i++) {
            float x=random.nextFloat()*150-12, y=random.nextFloat()*174;
            if(x>90 && y<65 || x<60 || (y>85&&y<154)) blossom(c,x,y,2.3f+random.nextFloat()*2.2f);
        }
        // Paper flecks are deterministic and rendered once into a cached bitmap.
        p.setColor(0x0c635e4f);
        for(int i=0;i<1400;i++) c.drawCircle(random.nextFloat()*300,random.nextFloat()*440,.25f,p);
        p.setTypeface(Typeface.create("serif", Typeface.NORMAL)); p.setColor(0xff303d35); p.setTextSize(29);
        float glyphStep=Math.min(35f,360f/Math.max(1,title.length()));
        float titleSize=Math.min(29f,glyphStep*.84f);
        p.setTextSize(titleSize);
        for(int i=0;i<title.length();i++) c.drawText(title.substring(i,i+1),242,73+i*glyphStep,p);
        p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        p.setTextSize(8); p.setColor(0xff667164);
        c.drawText("静读",252,242,p);
        p.setColor(0xff6f8074); p.setTextSize(7); p.setTextAlign(Paint.Align.CENTER);
        c.drawText(author,150,417,p);
        c.drawText("把日子，读得慢一些",150,429,p); p.setTextAlign(Paint.Align.LEFT);
        drawSpine(c,title);
        c.restore();
    }

    /** Spine strip baked into the cover artwork: shading, a crease, and the title stacked vertically. */
    private void drawSpine(Canvas c,String title) {
        final float w=36f;
        c.save();
        c.clipRect(0,0,w,440);
        p.setShader(new LinearGradient(0,0,w,0,
                new int[]{0x24ffffff,0x0affffff,0x12000000,0x3d000000},
                new float[]{0f,.30f,.62f,1f},Shader.TileMode.CLAMP));
        c.drawRect(0,0,w,440,p); p.setShader(null);
        p.setColor(0x33000000); p.setStrokeWidth(.8f); c.drawLine(w-.6f,0,w-.6f,440,p);
        p.setColor(0x40ffffff); c.drawLine(w-1.6f,0,w-1.6f,440,p);
        int n=title.length();
        if(n>24) { title=title.substring(0,23)+"…"; n=24; }
        if(n>0) {
            float step=Math.min(19f,(440f-72f)/n);
            float size=Math.max(8f,Math.min(16f,step*.84f));
            p.setTypeface(Typeface.create("serif",Typeface.NORMAL));
            p.setTextSize(size); p.setColor(0xff33403a); p.setTextAlign(Paint.Align.CENTER);
            float top=(440f-step*n)/2f;
            for(int i=0;i<n;i++) c.drawText(title.substring(i,i+1),w*.5f,top+step*i+step*.8f,p);
            p.setTextAlign(Paint.Align.LEFT);
        }
        c.restore();
    }

    private void mountain(Canvas c,float baseline,int color,int seed,float height) {
        Random r=new Random(seed); path.reset(); path.moveTo(-20,440); path.lineTo(-20,baseline);
        for(int i=-20;i<=340;i+=13) path.lineTo(i,baseline-r.nextFloat()*height);
        path.lineTo(340,440); path.close(); p.setColor(color); c.drawPath(path,p);
    }
    private void blossom(Canvas c,float x,float y,float size) {
        p.setColor(0xd9fff9ee);
        for(int j=0;j<5;j++) {
            double a=j*Math.PI*2/5;
            c.drawCircle(x+(float)Math.cos(a)*size,y+(float)Math.sin(a)*size,size*.75f,p);
        }
        p.setColor(0xb5d6aaa2); c.drawCircle(x,y,size*.36f,p);
    }
}
