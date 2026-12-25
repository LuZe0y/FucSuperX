package io.github.luze0y.fucsuperx;

/** Window-local burn-in policy. This class has no Android or SystemUI dependencies. */
final class SettingsStatusBarPolicy {
    static final long IDLE_HIDE_MS = 60_000;
    static final long SHIFT_INTERVAL_MS = 45_000;
    private static final int[] X = {0, 1, 1, 0, -1, -1, 0, 1, -1};
    private static final int[] Y = {0, 0, 1, 1, 1, 0, -1, -1, -1};

    private SettingsStatusBarPolicy() { }

    static boolean shouldHide(long now, long lastInteraction, boolean resumed,
                              boolean focused, boolean blocked) {
        return resumed && focused && !blocked && now >= lastInteraction
                && now - lastInteraction >= IDLE_HIDE_MS;
    }

    static int offsetX(long elapsed) { return X[phase(elapsed)]; }
    static int offsetY(long elapsed) { return Y[phase(elapsed)]; }

    private static int phase(long elapsed) {
        return (int) (Math.max(0, elapsed) / SHIFT_INTERVAL_MS % X.length);
    }

    /** Opaque, low-saturation theme colors keep contrast independent of glass sampling. */
    static int background(boolean dark, int scrollY, long elapsed) {
        int from = dark ? 0xFF171B22 : 0xFFE4E9F0;
        int to = dark ? 0xFF1F2630 : 0xFFD8E1EE;
        int weight = Math.min(4, Math.max(0, scrollY) / 160) + phase(elapsed) % 3;
        int color = 0xFF000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            int a = from >>> shift & 255, b = to >>> shift & 255;
            color |= ((a * (8 - weight) + b * weight + 4) / 8) << shift;
        }
        return color;
    }

    /** Android exposes light/dark system icons; exact icon RGB and opacity are OS-owned. */
    static boolean preferDarkIcons(int background) {
        return contrast(background, 0xFF000000) >= contrast(background, 0xFFFFFFFF);
    }

    static double contrast(int a, int b) {
        double x = luminance(a), y = luminance(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }

    private static double luminance(int color) {
        return 0.2126 * linear(color >>> 16 & 255)
                + 0.7152 * linear(color >>> 8 & 255) + 0.0722 * linear(color & 255);
    }

    private static double linear(int channel) {
        double s = channel / 255.0;
        return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }
}
