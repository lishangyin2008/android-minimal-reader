package com.quietreader.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import java.util.List;
import java.util.Locale;

/**
 * Pure painter: draws the reference project's archive shelf (ArchiveFileCarousel) on an Android
 * Canvas. The renderer owns no state beyond cached paints, paths, shaders and per-slot text labels;
 * pose, scroll and layout all come from {@link ShelfWaveModel}.
 *
 * <p>Every book is the same projected solid the reference builds: a front spine face, a receding
 * cover face (horizontal shear) and a top cap that shares the exact vertices of both faces, plus a
 * static floor shadow per slot. Faces are painted cover -> cap -> spine (ref
 * archive_wave.dart:1795-1839) and solids are painted in fixed ascending x order, never sorted by
 * lift (ref archive_wave.dart:1297-1298, 1519-1522).
 *
 * <p>Coordinates: the model, the canvas and {@link #bounds} are all in pixels. Only the renderer's
 * own typographic constants (reference dp values) are converted with the frame's density.
 */
final class ShelfWaveRenderer {
    /** Supplies the cover bitmap for one book; the caller is expected to generate and cache it. */
    interface CoverSource {
        Bitmap cover(Book book, int pixelWidth);
    }

    // ------------------------------------------------------------------ reference constants
    /** ref archive_wave.dart:1479 — floor shadow tail behind the spine. */
    private static final float TAIL_X_DP = -10f, TAIL_Y_DP = 10f;
    /** ref archive_wave.dart:1480 — floor shadow front lip is 1.4 logical px below the top face. */
    private static final float FLOOR_FRONT_DP = 1.4f;
    /** ref archive_wave.dart:1682/1693 — the spine front face is sheared .10 down per x px. */
    private static final float SPINE_SHEAR = .10f;
    /** ref archive_spine_title.dart:40-43 — 9pt, line height 1.08, weight 600. */
    private static final float TITLE_SIZE_DP = 9f, TITLE_LINE = 1.08f;
    /** ref archive_design.dart:31-40 — monospace archive code style. */
    private static final float CODE_SIZE_DP = 9f, CODE_TRACKING_EM = 1.05f / 9f;
    /** ref archive_wave.dart:748 — the cover plate is 118 x 166 logical px inside the face. */
    private static final float COVER_RATIO = 166f / 118f;
    /** ref archive_spine_title.dart:52 — at most seven runs, then an ellipsis. */
    private static final int MAX_RUNS = 7;
    /** ref archive_spine_title.dart:46 — a Latin run longer than 24 glyphs is cut to 23 + ellipsis. */
    private static final int MAX_LATIN_RUN = 24, LATIN_RUN_CUT = 23;
    private static final String ELLIPSIS = "\u2026";
    /** ref archive_spine_title.dart:9 — printable ASCII is kept together as one rotated run. */
    private static final int ASCII_PRINTABLE_LOW = 0x20, ASCII_PRINTABLE_HIGH = 0x7e;
    private static final int REGISTRATION_ALPHA = 128;

    private final boolean dark;

    // ------------------------------------------------------------------ reused paint / geometry
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint capFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint capStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint floorFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path capPath = new Path(), floorPath = new Path(), tickPath = new Path();
    private final Matrix spineMatrix = new Matrix(), coverMatrix = new Matrix();
    private final RectF box = new RectF();
    private final Rect clip = new Rect(), src = new Rect();
    private final float[] originOut = new float[2];
    private float sceneX, sceneY;
    private final float[] matrixValues = new float[9];
    private final Typeface serif, mono;

    // mapped palette
    private final int ink, muted, hairline, spineBase, coverBase, capTop, capBottom, capEdge, floorInk;

    // geometry cache: paths and shaders only change when spine/cover change (ref: translation must
    // not rebuild them — archive_wave.dart:1645-1647).
    private float geomSpine = -1f, geomCover = -1f;
    private Shader capShaderCache, floorShaderCache;

    // per-slot label cache: rebuilt only when the catalogue order or a title changes.
    private Slot[] slots = new Slot[0];
    /** Per-frame culling result, reused like the reference visibility projection. */
    private boolean[] visibleFlags = new boolean[0];

    ShelfWaveRenderer(Palette colors) {
        this.dark = colors != null && colors.dark;
        this.ink = colors == null ? 0xff303731 : colors.ink;
        this.muted = colors == null ? 0xff777d73 : colors.muted;
        int paper = colors == null ? 0xfffbf7ee : colors.paper;
        this.hairline = withAlpha(ink, dark ? 46 : 30);
        // ref archive_wave.dart:683-685 / 720-726: spine sits on a slightly darker plate than the
        // cover plate; both are opaque solids, never translucent.
        this.spineBase = dark ? blend(paper, 0xffffffff, .05f) : blend(paper, ink, .045f);
        this.coverBase = paper;
        // ref archive_wave.dart:1804-1824: top cap gradient + hairline stroke.
        this.capTop = dark ? blend(paper, 0xffffffff, .11f) : blend(paper, ink, .10f);
        this.capBottom = paper;
        this.capEdge = dark
                ? withAlpha(0xfff6f6f6, 61)
                : withAlpha(blend(ink, paper, .60f), 61);
        // ref archive_wave.dart:1490: dark themes use milk, light themes a warm grey.
        this.floorInk = dark ? blend(paper, 0xffffffff, .50f) : blend(ink, muted, .50f);
        fill.setFilterBitmap(true);   // the cover plate is sheared + scaled; keep it smooth
        fill.setDither(true);
        this.serif = Typeface.create("serif", Typeface.NORMAL);
        this.mono = Typeface.create("monospace", Typeface.NORMAL);
        capStroke.setStyle(Paint.Style.STROKE);
        line.setStyle(Paint.Style.STROKE);
        glyph.setTypeface(serif);
    }

    // ------------------------------------------------------------------ small helpers

    private static float dp(float value, float density) {
        return value * density;
    }

    private static float clamp01(float value) {
        if (Float.isNaN(value)) return 0f;
        return value < 0f ? 0f : (value > 1f ? 1f : value);
    }

    private static float min4(float a, float b, float c, float d) {
        return Math.min(Math.min(a, b), Math.min(c, d));
    }

    private static float max4(float a, float b, float c, float d) {
        return Math.max(Math.max(a, b), Math.max(c, d));
    }

    private static float min6(float a, float b, float c, float d, float e, float f) {
        return Math.min(min4(a, b, c, d), Math.min(e, f));
    }

    private static float max6(float a, float b, float c, float d, float e, float f) {
        return Math.max(max4(a, b, c, d), Math.max(e, f));
    }

    private static int withAlpha(int color, int alpha) {
        return (Math.max(0, Math.min(255, alpha)) << 24) | (color & 0xffffff);
    }

    private static int blend(int from, int to, float amount) {
        float t = clamp01(amount);
        int a = Math.round((from >>> 24) + ((to >>> 24) - (from >>> 24)) * t);
        int r = Math.round(((from >> 16) & 0xff) + (((to >> 16) & 0xff) - ((from >> 16) & 0xff)) * t);
        int g = Math.round(((from >> 8) & 0xff) + (((to >> 8) & 0xff) - ((from >> 8) & 0xff)) * t);
        int b = Math.round((from & 0xff) + ((to & 0xff) - (from & 0xff)) * t);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    // ------------------------------------------------------------------ public API

    /**
     * Draws the whole bank.
     *
     * <p>Assumption recorded for the wiring: {@code model.origin(index, out)} is the scene-space
     * top-front-left corner in pixels of that volume, i.e. it already contains the slot x position,
     * the rail offset, the pull-out and the lift. {@code scrollPx} is applied on top as a pure
     * translation (the model's focus is the committed detent); {@code dragPull} translates the whole
     * bank down by that many pixels so the sheet drag reads as pulling the shelf.
     */
    void draw(Canvas canvas, ShelfWaveModel model, List<Book> books, float scrollPx, float dragPull,
              float density, CoverSource covers) {
        if (canvas == null || model == null || books == null || books.isEmpty()) return;
        ensureSlots(books);
        if (!prepareGeometry(model, density)) return;
        final float offX = -scrollPx, offY = dragPull;
        final float focus = model.focus();
        int count = books.size();
        if (model.count() > 0) count = Math.min(count, model.count());
        canvas.getClipBounds(clip);
        // ref archive_wave.dart:1459-1466 — only slots that can overlap the clip are mounted; a
        // displaced cabin's clip reaches past the viewport, so the range grows by that strip (capped).
        final int first = model.firstCandidate(clip.left);
        final int last = Math.min(count - 1, model.lastCandidate(clip.right));
        if (first > last) return;
        // ref archive_wave.dart:1325-1373 — one visibility projection shared by both passes.
        if (visibleFlags.length < count) visibleFlags = java.util.Arrays.copyOf(visibleFlags, count);
        for (int i = first; i <= last; i++) visibleFlags[i] = visible(model, i, offX, offY);
        // ref archive_wave.dart:1519-1522 — every floor shadow first, then the solids ascending.
        for (int i = first; i <= last; i++) {
            if (visibleFlags[i]) drawFloor(canvas, model, i, offX, offY);
        }
        for (int i = first; i <= last; i++) {
            if (visibleFlags[i]) drawVolume(canvas, model, books, i, offX, offY, density, covers);
        }
    }

    /**
     * Screen rectangle of one book (front + cap projected solid), used for hit testing and for the
     * fly-out transition. ref archive_wave.dart:1881-1892 — exact projected bounds, no matrices.
     */
    boolean bounds(ShelfWaveModel model, List<Book> books, float scrollPx, float dragPull,
                   float density, int index, RectF out) {
        if (model == null || books == null || out == null) return false;
        if (index < 0 || index >= books.size()) return false;
        if (!(model.cover() > 0f) || !(model.spine() > 0f)) return false;
        place(model, index, -scrollPx, dragPull);
        final float top = sceneY + model.cover() * model.depthY();
        out.set(sceneX, top, sceneX + model.footprint(),
                sceneY + model.bodyHeight() + model.spine() * SPINE_SHEAR);
        return true;
    }

    // ------------------------------------------------------------------ scene geometry + shadows

    /**
     * Scene-space origin of the volume's front-top-left corner.
     *
     * <p>ref archive_wave.dart:1459-1466 + 1363-1364 + 1663-1675: the shelf start puts the focused
     * footprint in the middle, each volume advances by one pitch, the row rail shifts it sideways out
     * of the bank, and {@link ShelfWaveModel#origin} adds the per-book pull/lift pose.
     */
    private void place(ShelfWaveModel model, int index, float offX, float offY) {
        model.origin(index, originOut);
        sceneX = shelfStart(model) + (index - model.focus()) * model.pitch() + originOut[0] + offX;
        sceneY = model.railY(index - model.focus()) + originOut[1] + offY;
    }

    /** ref archive_wave.dart:1459-1462 — viewport/2 - footprint/2 + pullDepth. */
    private float shelfStart(ShelfWaveModel model) {
        return model.viewportWidth() * .5f - model.footprint() * .5f
                + model.pullDistance() * model.depthX();
    }

    /** x of a slot's un-posed (un-pulled) position: ref archive_wave.dart:1364, 1500-1507. */
    private float slotX(ShelfWaveModel model, int index, float offX) {
        return shelfStart(model) + (index - model.focus()) * model.pitch() + offX;
    }

    private void semanticBounds(ShelfWaveModel model, int index, float offX, float offY) {
        place(model, index, offX, offY);
        final float cover = model.cover();
        box.set(sceneX, sceneY + cover * model.depthY(),
                sceneX + model.footprint(),
                sceneY + model.bodyHeight() + model.spine() * SPINE_SHEAR);
    }

    private boolean visible(ShelfWaveModel model, int index, float offX, float offY) {
        semanticBounds(model, index, offX, offY);
        return box.left < clip.right && box.right > clip.left
                && box.top < clip.bottom && box.bottom > clip.top;
    }

    /**
     * ref archive_wave.dart:1473-1509 — one static floor shadow per slot. The shadow does not follow
     * the lift or the pull-out: it anchors at the un-posed foot of the volume, so a lifted book
     * visibly leaves its mark on the shelf.
     */
    private void drawFloor(Canvas canvas, ShelfWaveModel model, int index, float offX, float offY) {
        final float x = slotX(model, index, offX);
        final float y = model.railY(index - model.focus()) + model.baseY() + model.bodyHeight() + offY;
        canvas.save();
        canvas.translate(x, y);
        canvas.drawPath(floorPath, floorFill);
        canvas.restore();
    }

    /**
     * Builds the local (translation-free) cap and floor paths plus their shaders. ref
     * archive_wave.dart:1645-1647,1696-1707,1479-1497: translation does not change a book's cap
     * geometry or gradient, so they are cached and only rebuilt when spine/cover change.
     */
    private boolean prepareGeometry(ShelfWaveModel model, float density) {
        final float spine = model.spine(), cover = model.cover();
        if (!(spine > 0f) || !(cover > 0f) || !(model.bodyHeight() > 0f)) return false;
        if (spine == geomSpine && cover == geomCover && capShaderCache != null) return true;
        geomSpine = spine;
        geomCover = cover;
        final float dx = model.depthX(), dy = model.depthY();
        final float depthW = cover * dx, depthH = cover * dy;
        // ref archive_wave.dart:1696-1707 — the top cap shares the front-top edge and the back-top
        // edge with the two faces.
        capPath.reset();
        capPath.moveTo(0f, 0f);
        capPath.lineTo(spine, spine * SPINE_SHEAR);
        capPath.lineTo(spine + depthW, spine * SPINE_SHEAR + depthH);
        capPath.lineTo(depthW, depthH);
        capPath.close();
        // Analytic bounds of the four cap vertices: Path.computeBounds is deprecated on API 34+.
        final float frontY = spine * SPINE_SHEAR;
        final float capTopY = min4(0f, frontY, frontY + depthH, depthH);
        final float capBottomY = max4(0f, frontY, frontY + depthH, depthH);
        capShaderCache = new LinearGradient(0f, capTopY, 0f, capBottomY, capTop, capBottom, Shader.TileMode.CLAMP);
        capFill.setShader(capShaderCache);
        capStroke.setStrokeWidth(dp(.4f, density));
        capStroke.setColor(capEdge);
        // ref archive_wave.dart:1479-1489 — footprint hexagon: front lip, receding depth, back tail.
        final float lip = dp(FLOOR_FRONT_DP, density);
        final float tailX = dp(TAIL_X_DP, density), tailY = dp(TAIL_Y_DP, density);
        floorPath.reset();
        floorPath.moveTo(0f, 0f);
        floorPath.lineTo(spine, lip);
        floorPath.lineTo(spine + depthW, lip + depthH);
        floorPath.lineTo(depthW, depthH);
        floorPath.lineTo(depthW + tailX, depthH + tailY);
        floorPath.lineTo(tailX, tailY);
        floorPath.close();
        // Analytic bounds of the six floor vertices (Path.computeBounds is deprecated on API 34+).
        final float floorLeft = min6(0f, tailX, spine, spine + depthW, depthW, depthW + tailX);
        final float floorRight = max6(0f, tailX, spine, spine + depthW, depthW, depthW + tailX);
        final float floorTop = min6(0f, tailY, lip, lip + depthH, depthH, depthH + tailY);
        final float floorBottom = max6(0f, tailY, lip, lip + depthH, depthH, depthH + tailY);
        // ref archive_wave.dart:1490-1496 — top-right to bottom-left, ink fading to nothing.
        floorShaderCache = new LinearGradient(floorRight, floorTop, floorLeft, floorBottom,
                withAlpha(floorInk, 26), withAlpha(floorInk, 0), Shader.TileMode.CLAMP);
        floorFill.setShader(floorShaderCache);
        return true;
    }

    // ------------------------------------------------------------------ one book solid

    /**
     * One volume, painted cover face -> top cap -> spine face (ref archive_wave.dart:1795-1839).
     * The face matrices are the reference matrices verbatim (ref archive_wave.dart:1677-1694):
     * <pre>spine: x' = ox + x,                  y' = oy + .10 x + y
     * cover: x' = ox + spine + depthX * x,   y' = oy + .10 spine + depthY * x + y</pre>
     */
    private void drawVolume(Canvas canvas, ShelfWaveModel model, List<Book> books, int index,
                            float offX, float offY, float density, CoverSource covers) {
        place(model, index, offX, offY);
        final float ox = sceneX, oy = sceneY;
        final float spine = model.spine();
        final float dx = model.depthX(), dy = model.depthY();
        final float weight = clamp01(model.weight(index));
        final Slot slot = index < slots.length && slots[index] != null ? slots[index] : null;
        if (slot == null) return;
        // 1) cover face first: it recedes under the cap and the neighbouring spine.
        matrixValues[0] = dx; matrixValues[1] = 0f; matrixValues[2] = ox + spine;
        matrixValues[3] = dy; matrixValues[4] = 1f; matrixValues[5] = oy + spine * SPINE_SHEAR;
        matrixValues[6] = 0f; matrixValues[7] = 0f; matrixValues[8] = 1f;
        coverMatrix.setValues(matrixValues);
        canvas.save();
        canvas.concat(coverMatrix);
        drawCoverFace(canvas, model, books, index, slot, density, covers);
        canvas.restore();
        // 2) top cap: same vertices as both faces, so the solid stays watertight.
        canvas.save();
        canvas.translate(ox, oy);
        canvas.drawPath(capPath, capFill);
        canvas.drawPath(capPath, capStroke);
        canvas.restore();
        // 3) spine last, covering the shared front edges.
        matrixValues[0] = 1f; matrixValues[1] = 0f; matrixValues[2] = ox;
        matrixValues[3] = SPINE_SHEAR; matrixValues[4] = 1f; matrixValues[5] = oy;
        matrixValues[6] = 0f; matrixValues[7] = 0f; matrixValues[8] = 1f;
        spineMatrix.setValues(matrixValues);
        canvas.save();
        canvas.concat(spineMatrix);
        drawSpineFace(canvas, model, slot, density, weight);
        canvas.restore();
    }

    /**
     * ref archive_wave.dart:712-764 — cover plate: archive code row, 118:166 cover image inset by
     * 10/9/10/8, then the file code. ref archive_wave.dart:1848-1866 — while the bitmap is missing
     * the reference paints ink bones, which we reuse as the placeholder.
     */
    private void drawCoverFace(Canvas canvas, ShelfWaveModel model, List<Book> books, int index,
                               Slot slot, float density, CoverSource covers) {
        final float w = model.cover(), h = model.bodyHeight();
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(coverBase);
        canvas.drawRect(0f, 0f, w, h, fill);
        drawPlateEdges(canvas, 0f, 0f, w, h, density);
        final float padL = dp(10f, density), padT = dp(9f, density), padR = dp(10f, density), padB = dp(8f, density);
        glyph.setTypeface(mono);
        glyph.setTextAlign(Paint.Align.LEFT);
        glyph.setLetterSpacing(CODE_TRACKING_EM);
        glyph.setTextSize(dp(CODE_SIZE_DP, density));
        glyph.setColor(muted);
        final Paint.FontMetrics monoFm = glyph.getFontMetrics();
        final float rowH = monoFm.descent - monoFm.ascent;
        canvas.drawText(slot.coverCode, 0, slot.coverCode.length(), padL, padT - monoFm.ascent, glyph);
        final float imgTop = padT + rowH + dp(7f, density);
        final float imgW = Math.max(0f, w - padL - padR);
        final float fileBaseline = h - padB - monoFm.descent;
        final float imgBottomLimit = fileBaseline + monoFm.ascent - dp(4f, density);
        float imgH = Math.min(imgW * COVER_RATIO, imgBottomLimit - imgTop);
        // ref archive_wave.dart:968-970 — only the crest and its two neighbours mount a real cover.
        final boolean near = Math.abs(model.focus() - index) <= 1.5f;
        Bitmap bitmap = null;
        if (near && covers != null && imgW > 0f && imgH > 0f) {
            bitmap = covers.cover(books.get(index), Math.max(1, (int) Math.ceil(imgW)));
        }
        if (bitmap != null && !bitmap.isRecycled() && imgH > 0f) {
            drawCoverPlate(canvas, bitmap, padL, imgTop, imgW, imgH);
        } else {
            drawCoverBones(canvas, w, h, density);
        }
        glyph.setTypeface(mono);
        glyph.setTextAlign(Paint.Align.LEFT);
        glyph.setLetterSpacing(CODE_TRACKING_EM);
        glyph.setTextSize(dp(CODE_SIZE_DP, density));
        glyph.setColor(muted);
        canvas.drawText(slot.fileCode, 0, slot.fileCode.length(), padL, fileBaseline, glyph);
        glyph.setLetterSpacing(0f);
    }

    /** ref archive_wave.dart:1848-1866 — the reference's loading bones, used when no bitmap yet. */
    private void drawCoverBones(Canvas canvas, float w, float h, float density) {
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(withAlpha(ink, 19));
        final float left = dp(10f, density), right = w - dp(10f, density);
        if (right <= left) return;
        canvas.drawRect(left, dp(10f, density), right, Math.max(dp(10f, density), h - dp(54f, density)), fill);
        canvas.drawRect(left, h - dp(31f, density), left + (right - left) * .7f, h - dp(26f, density), fill);
        canvas.drawRect(left, h - dp(18f, density), left + (right - left) * .45f, h - dp(14f, density), fill);
    }

    /** Centre-crops the cover bitmap into the 118:166 plate; the pose matrix supplies the shear. */
    private void drawCoverPlate(Canvas canvas, Bitmap bitmap, float left, float top, float w, float h) {
        final int bw = bitmap.getWidth(), bh = bitmap.getHeight();
        if (bw <= 0 || bh <= 0 || w <= 0f || h <= 0f) return;
        final float srcRatio = (float) bw / (float) bh, dstRatio = w / h;
        if (srcRatio > dstRatio) {
            final int crop = Math.max(1, Math.min(bw, Math.round(bh * dstRatio)));
            final int x = Math.max(0, (bw - crop) / 2);
            src.set(x, 0, Math.min(bw, x + crop), bh);
        } else {
            final int crop = Math.max(1, Math.min(bh, Math.round(bw / dstRatio)));
            final int y = Math.max(0, (bh - crop) / 2);
            src.set(0, y, bw, Math.min(bh, y + crop));
        }
        box.set(left, top, left + w, top + h);
        canvas.save();
        canvas.clipRect(box);
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(null);
        fill.setColor(0xffffffff);
        canvas.drawBitmap(bitmap, src, box, fill);
        canvas.restore();
    }

    /**
     * ref app_ui.dart:1486-1492 — ContentPanel border .7 logical px; ref archive_design.dart:246-286 —
     * ArchiveRegistration corner marks (inset .5, tick length min(7, min(w,h)/3)).
     */
    private void drawPlateEdges(Canvas canvas, float left, float top, float right, float bottom, float density) {
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(dp(.7f, density));
        line.setColor(hairline);
        canvas.drawRect(left, top, right, bottom, line);
        final float inset = dp(.5f, density);
        final float l = left + inset, t = top + inset, r = right - inset, b = bottom - inset;
        final float length = Math.min(dp(7f, density), Math.min(r - l, b - t) / 3f);
        if (length <= 0f) return;
        line.setColor(withAlpha(ink, REGISTRATION_ALPHA));
        tickPath.reset();
        tickPath.moveTo(l + length, t); tickPath.lineTo(l, t); tickPath.lineTo(l, t + length);
        tickPath.moveTo(r - length, t); tickPath.lineTo(r, t); tickPath.lineTo(r, t + length);
        tickPath.moveTo(l + length, b); tickPath.lineTo(l, b); tickPath.lineTo(l, b - length);
        tickPath.moveTo(r - length, b); tickPath.lineTo(r, b); tickPath.lineTo(r, b - length);
        canvas.drawPath(tickPath, line);
    }

    /**
     * ref archive_wave.dart:673-710 — spine plate: archive number (FittedBox scaleDown), vertical
     * title, contact dot; ref archive_wave.dart:683-690 — opaque plate, never translucent, so the
     * book behind never bleeds through.
     */
    private void drawSpineFace(Canvas canvas, ShelfWaveModel model, Slot slot, float density, float weight) {
        final float w = model.spine(), h = model.bodyHeight();
        // The focused volume rises out of the bank's shadow; expression of that in plate ink is our
        // only deliberate colour deviation from the reference (see REPORT).
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(blend(spineBase, 0xffffffff, weight * (dark ? .07f : .10f)));
        canvas.drawRect(0f, 0f, w, h, fill);
        drawPlateEdges(canvas, 0f, 0f, w, h, density);
        final float padT = dp(9f, density);
        glyph.setTypeface(mono);
        glyph.setTextAlign(Paint.Align.CENTER);
        glyph.setLetterSpacing(CODE_TRACKING_EM);
        float size = dp(CODE_SIZE_DP, density);
        glyph.setTextSize(size);
        glyph.setColor(muted);
        final float maxW = Math.max(dp(2f, density), w - dp(2f, density));
        float measured = glyph.measureText(slot.number);
        if (measured > maxW && measured > 0f) {
            size *= maxW / measured;
            glyph.setTextSize(size);
        }
        final Paint.FontMetrics monoFm = glyph.getFontMetrics();
        final float codeH = monoFm.descent - monoFm.ascent;
        canvas.drawText(slot.number, 0, slot.number.length(), w * .5f, padT - monoFm.ascent, glyph);
        final float dotR = dp(3f, density);
        final float dotCy = h - dp(9f, density) - dotR;
        fill.setColor(muted);
        canvas.drawCircle(w * .5f, dotCy, dotR, fill);
        final float areaTop = padT + codeH + dp(10f, density);
        final float areaBottom = dotCy - dotR - dp(6f, density);
        glyph.setLetterSpacing(0f);
        drawSpineTitle(canvas, slot, dp(1f, density), areaTop, w - dp(1f, density), areaBottom, density);
    }

    /**
     * ref archive_spine_title.dart:5-52 — printable ASCII stays one rotated run, every other glyph is
     * its own stacked line, at most seven runs then an ellipsis, and the whole column is scaled down
     * to the plate (FittedBox scaleDown). Glyphs are painted from the title's character range, so no
     * per-frame strings are built.
     */
    private void drawSpineTitle(Canvas canvas, Slot slot, float left, float top, float right,
                                float bottom, float density) {
        final float areaW = right - left, areaH = bottom - top;
        if (slot.runCount == 0 || areaW <= 0f || areaH <= 0f) return;
        final float size = dp(TITLE_SIZE_DP, density);
        final float advance = size * TITLE_LINE;
        glyph.setTypeface(serif);
        glyph.setTextSize(size);
        glyph.setTextAlign(Paint.Align.CENTER);
        glyph.setLetterSpacing(0f);
        if (slot.measuredDensity != density) measureSpineTitle(slot, density, advance);
        final Paint.FontMetrics fm = glyph.getFontMetrics();
        final float textH = fm.descent - fm.ascent;
        final float ellipsisW = glyph.measureText(ELLIPSIS);
        final float naturalH = slot.naturalH;
        final float widest = slot.widest;
        final float scale = Math.min(1f, Math.min(areaW / Math.max(1f, widest), areaH / Math.max(1f, naturalH)));
        if (!(scale > 0f)) return;
        canvas.save();
        canvas.translate(left + areaW * .5f, top + areaH * .5f);
        if (scale < 1f) canvas.scale(scale, scale);
        float cursor = -naturalH * .5f;
        final float baselineInLine = -(fm.ascent + fm.descent) * .5f;
        for (int i = 0; i < slot.runCount; i++) {
            final int start = slot.runStart[i], end = slot.runEnd[i];
            if (slot.runLatin[i]) {
                final float runW = glyph.measureText(slot.title, start, end);
                canvas.save();
                canvas.translate(0f, cursor);
                canvas.rotate(90f);
                canvas.drawText(slot.title, start, end, runW * .5f, baselineInLine, glyph);
                if (slot.runCut[i]) canvas.drawText(ELLIPSIS, runW + ellipsisW * .5f, baselineInLine, glyph);
                canvas.restore();
                cursor += slot.runHeight[i];
            } else {
                final float baseline = cursor + (advance - textH) * .5f - fm.ascent;
                canvas.drawText(slot.title, start, end, 0f, baseline, glyph);
                cursor += slot.runHeight[i];
            }
        }
        if (slot.ellipsis) {
            final float baseline = cursor + (advance - textH) * .5f - fm.ascent;
            canvas.drawText(ELLIPSIS, 0f, baseline, glyph);
        }
        canvas.restore();
    }

    /**
     * Measures the stacked runs once per title (ref archive_spine_title.dart lays the column out on
     * build, not per paint). Widths are cached on the slot and only redone when density changes.
     */
    private void measureSpineTitle(Slot slot, float density, float advance) {
        glyph.setTypeface(serif);
        glyph.setTextSize(dp(TITLE_SIZE_DP, density));
        glyph.setTextAlign(Paint.Align.CENTER);
        glyph.setLetterSpacing(0f);
        final float textH = glyph.getFontMetrics().descent - glyph.getFontMetrics().ascent;
        final float ellipsisW = glyph.measureText(ELLIPSIS);
        float naturalH = 0f, widest = 0f;
        for (int i = 0; i < slot.runCount; i++) {
            final int start = slot.runStart[i], end = slot.runEnd[i];
            if (slot.runLatin[i]) {
                float runW = glyph.measureText(slot.title, start, end);
                if (slot.runCut[i]) runW += ellipsisW;
                slot.runHeight[i] = runW;   // rotated a quarter turn: width becomes line height
                slot.runWide[i] = textH;
            } else {
                slot.runHeight[i] = advance;
                slot.runWide[i] = glyph.measureText(slot.title, start, end);
            }
            naturalH += slot.runHeight[i];
            widest = Math.max(widest, slot.runWide[i]);
        }
        if (slot.ellipsis) {
            naturalH += advance;
            widest = Math.max(widest, ellipsisW);
        }
        slot.naturalH = naturalH;
        slot.widest = widest;
        slot.measuredDensity = density;
    }

    // ------------------------------------------------------------------ slot label cache

    private void ensureSlots(List<Book> books) {
        final int n = books.size();
        if (slots.length < n) slots = java.util.Arrays.copyOf(slots, n);
        for (int i = 0; i < n; i++) {
            final Book book = books.get(i);
            if (book == null) continue;
            Slot slot = slots[i];
            if (slot == null) {
                slot = new Slot();
                slots[i] = slot;
            }
            if (slot.id == book.id && slot.title.equals(book.title)) continue;
            slot.id = book.id;
            slot.title = book.title == null ? "" : book.title;
            // ref archive_wave.dart:644 — the number is the book's 1-based shelf position.
            slot.number = String.format(Locale.ROOT, "%02d", i + 1);
            slot.coverCode = String.format(Locale.ROOT, "NO.%03d", i + 1);
            slot.fileCode = String.format(Locale.ROOT, "WK-%05d", book.id);
            buildRuns(slot);
        }
    }

    /** ref archive_spine_title.dart:5-30 — split into stacked runs, printable ASCII kept together. */
    private static void buildRuns(Slot slot) {
        slot.runCount = 0;
        slot.ellipsis = false;
        slot.measuredDensity = -1f;
        final String title = slot.title;
        final int n = title.length();
        int i = 0, latinStart = -1;
        while (i < n) {
            final int codePoint = title.codePointAt(i);
            final int length = Character.charCount(codePoint);
            final boolean ascii = codePoint >= ASCII_PRINTABLE_LOW && codePoint <= ASCII_PRINTABLE_HIGH;
            if (ascii) {
                if (latinStart < 0) latinStart = i;
                i += length;
                continue;
            }
            if (latinStart >= 0) {
                pushLatin(slot, latinStart, i);
                latinStart = -1;
            }
            if (slot.runCount >= MAX_RUNS) {
                slot.ellipsis = true;
                return;
            }
            pushRun(slot, i, i + length, false, false);
            i += length;
        }
        if (latinStart >= 0) pushLatin(slot, latinStart, n);
    }

    /** ref archive_spine_title.dart:16-24,44-49 — trim, then 24+ glyph runs lose to 23 + ellipsis. */
    private static void pushLatin(Slot slot, int start, int end) {
        final String title = slot.title;
        while (start < end && isRunSpace(title.charAt(start))) start++;
        while (end > start && isRunSpace(title.charAt(end - 1))) end--;
        if (start >= end) return;
        if (slot.runCount >= MAX_RUNS) {
            slot.ellipsis = true;
            return;
        }
        int cut = start, total = 0;
        while (cut < end) {
            cut += Character.charCount(title.codePointAt(cut));
            total++;
        }
        boolean truncated = false;
        if (total > MAX_LATIN_RUN) {
            truncated = true;
            cut = start;
            int kept = 0;
            while (cut < end && kept < LATIN_RUN_CUT) {
                cut += Character.charCount(title.codePointAt(cut));
                kept++;
            }
        }
        pushRun(slot, start, truncated ? cut : end, true, truncated);
    }

    private static boolean isRunSpace(char value) {
        return Character.isWhitespace(value) || Character.isSpaceChar(value);
    }

    private static void pushRun(Slot slot, int start, int end, boolean latin, boolean truncated) {
        if (slot.runCount >= MAX_RUNS) {
            slot.ellipsis = true;
            return;
        }
        final int index = slot.runCount++;
        slot.runStart[index] = start;
        slot.runEnd[index] = end;
        slot.runLatin[index] = latin;
        slot.runCut[index] = truncated;
    }

    /** Per-slot text cache; arrays are reused, only rebuilt when the slot content changes. */
    private static final class Slot {
        long id = Long.MIN_VALUE;
        String title = "";
        String number = "01";
        String coverCode = "NO.001";
        String fileCode = "WK-00000";
        int runCount;
        boolean ellipsis;
        float naturalH, widest, measuredDensity = -1f;
        final int[] runStart = new int[MAX_RUNS + 1];
        final int[] runEnd = new int[MAX_RUNS + 1];
        final boolean[] runLatin = new boolean[MAX_RUNS + 1];
        final boolean[] runCut = new boolean[MAX_RUNS + 1];
        final float[] runHeight = new float[MAX_RUNS + 2];
        final float[] runWide = new float[MAX_RUNS + 2];
    }
}
