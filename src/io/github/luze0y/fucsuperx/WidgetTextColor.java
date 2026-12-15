package io.github.luze0y.fucsuperx;

/** Shared by the settings editor and the launcher hook. Zero means system color. */
final class WidgetTextColor {
    static final String WHITE = "persist.land.widget_text_on_dark";
    static final String BLACK = "persist.land.widget_text_on_light";
    static final String AUTO = "auto";

    private WidgetTextColor() {}

    static int parse(String value) {
        if (value == null) return 0;
        String rgb = value.trim();
        if (rgb.startsWith("#")) rgb = rgb.substring(1);
        if (rgb.length() != 6 || !rgb.matches("[0-9A-Fa-f]{6}")) return 0;
        return 0xff000000 | Integer.parseInt(rgb, 16);
    }

    static String format(int color) {
        return String.format(java.util.Locale.ROOT, "#%06X", color & 0xffffff);
    }

    static int replace(int original, int white, int black) {
        int r = (original >>> 16) & 255, g = (original >>> 8) & 255, b = original & 255;
        int min = Math.min(r, Math.min(g, b)), max = Math.max(r, Math.max(g, b));
        if (max - min > 18 || (original >>> 24) == 0) return original;
        int target = min >= 210 ? white : max <= 65 ? black : 0;
        return target == 0 ? original : (original & 0xff000000) | (target & 0xffffff);
    }
}
