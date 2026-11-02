package com.quietreader.app;

/** Geometry and hit testing across narrow, normal, landscape and tablet viewports. */
public final class ShelfGridModelTest {
    private static int checks;
    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        float[][] sizes = {{240, 480}, {360, 720}, {412, 892}, {800, 360}, {1280, 800}};
        for (float density : new float[]{1f, 2.75f}) {
            for (float[] size : sizes) {
                ShelfGridModel model = new ShelfGridModel();
                model.configure(29, size[0] * density, size[1] * density, density);
                check(model.columns >= 1 && model.columns <= 6, "responsive columns");
                check(model.left >= 0, "grid inside viewport");
                check(model.clamp(-100) == 0, "top clamp");
                check(model.clamp(Float.MAX_VALUE) == model.maxScroll, "bottom clamp");
                for (int index = 0; index < 29; index++) {
                    float scroll = model.clamp(index / model.columns * model.rowHeight);
                    float x = model.x(index), y = model.y(index, scroll);
                    check(model.hit(x + model.coverWidth / 2, y + model.coverHeight / 2, scroll, 29) == index,
                            "scrolled cover hit " + index);
                    check(x + model.coverWidth <= size[0] * density, "cover right edge");
                    check(model.hit(x + model.coverWidth / 2, y + model.coverHeight + 5 * density, scroll, 29) == -1,
                            "label is not a cover hit");
                }
                check(model.hit(-1, model.top, 0, 29) == -1, "left gutter");

                // Host chrome: 120dp header + group strip above, info panel below.
                float topInset = 120f * density, bottomInset = 178f * density, height = size[1] * density;
                model.configure(29, size[0] * density, height, density, topInset, bottomInset);
                check(model.top >= topInset, "first row clears the header");
                check(model.y(0, 0) >= topInset, "first row not covered at scroll 0");
                float lastBottom = model.y(28, model.maxScroll) + model.rowHeight;
                check(lastBottom <= height - bottomInset + 0.5f || model.maxScroll == 0,
                        "last row scrolls fully above the info panel");
                check(model.clamp(Float.MAX_VALUE) == model.maxScroll, "inset bottom clamp");
                check(model.maxScroll >= 0, "inset max scroll");
                model.configure(29, size[0] * density, height, density);
                check(model.top == 94f * density, "default top keeps the 94dp margin");
                check(model.bottom == height, "default bottom is the viewport");
                model.configure(0, size[0] * density, size[1] * density, density);
                check(model.maxScroll == 0, "empty shelf no scroll");
                check(model.hit(model.left + 1, model.top + 1, 0, 0) == -1, "empty shelf no hit");
            }
        }
        System.out.println("ShelfGridModel: " + checks + " checks passed");
    }
}
