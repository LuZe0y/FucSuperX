package io.github.luze0y.fucsuperx;

import java.util.function.BiFunction;

/** Geometry in dp. No SystemUI objects or per-frame preference reads. */
final class IosLayout {
    static final int STYLE = 5;
    static final String PREFIX = "persist.land.sb_capsule_ios_";
    static final IosLayout DEFAULT = new IosLayout((key, def) -> def);

    final float signal, wifi, rat, battery;
    final float inset, offset;
    private final float sw, wb, sr, rb;
    final boolean showType, outlineBattery, insidePercent, rightPercent, inlineBolt, roaming, readouts, clockStatus;
    final int ratWeight, batteryWeight, clockWeight;
    final float clockSize, clockX, clockY;

    IosLayout(BiFunction<String, String, String> get) {
        float all = scale(get, "all");
        signal = all * scale(get, "signal");
        wifi = all * scale(get, "wifi");
        rat = all * scale(get, "rat");
        battery = all * scale(get, "battery");
        showType = enabled(get, "type", true);
        outlineBattery = "ios26".equals(get.apply(PREFIX + "battery_style", "classic").trim());
        // Preserve the original toggle values and sharing IDs for both battery styles.
        String position = outlineBattery ? get.apply(PREFIX + "outline_percent", "0").trim()
                : get.apply(PREFIX + "percent", "1").trim();
        rightPercent = "right".equals(position);
        insidePercent = "1".equals(position) || (!outlineBattery && !rightPercent && !"0".equals(position));
        inlineBolt = enabled(get, "bolt", true);
        roaming = enabled(get, "roaming", false);
        readouts = enabled(get, "readouts", false);
        clockStatus = enabled(get, "clock_status", false);
        ratWeight = weight(get, "rat_weight", 650);
        batteryWeight = weight(get, "battery_weight", 700);
        clockWeight = weight(get, "clock_weight", 0);
        clockSize = value(get, "clock_size", 0, 0, 30);
        clockX = value(get, "clock_x", 0, -10, 10);
        clockY = value(get, "clock_y", 0, -10, 10);
        inset = value(get, "inset", 0, 0, 20);
        offset = value(get, "offset", 0, -8, 8);

        sw = gap(get, "signal_wifi", signal, wifi);
        wb = gap(get, "wifi_battery", wifi, battery);
        sr = gap(get, "signal_rat", signal, rat);
        rb = gap(get, "rat_battery", rat, battery);
    }

    static final float RAT_WIDTH = 19f;
    static final float BATTERY_WIDTH = 27f;
    static final float BAR_STEP = 5f, BAR_WIDTH = 3.55f;
    static final float WIFI_RADIUS = 10.65f, WIFI_STROKE = 2.65f;
    private static final float WIFI_INSET = 8.5f - WIFI_RADIUS * (float) Math.sin(Math.toRadians(41))
            - WIFI_STROKE / 2;

    float rightDigitsWidth(int level) {
        if (!rightPercent) return 0;
        return 8f * (level >= 100 ? 3 : level >= 10 ? 2 : 1);
    }

    boolean largeBolt(boolean charging) {
        return charging && inlineBolt && !insidePercent;
    }

    /** Reserve optional marks only while visible. Both transports use the same battery anchor. */
    final class Row {
        final float signalWidth, batteryWidth, digitsWidth, digitsGap, slot, wifiStart, ratStart, gap, padding;
        final boolean outsideBolt, showR;

        Row(boolean isRoaming, boolean charging, boolean tight, int level) {
            showR = roaming && isRoaming;
            outsideBolt = !inlineBolt && charging;
            signalWidth = (showR ? 26 : 19) * signal;
            digitsWidth = rightDigitsWidth(level);
            digitsGap = rightPercent ? (tight ? 1 : 2) : 0;
            batteryWidth = (BATTERY_WIDTH + (outsideBolt ? 7 : 0) + digitsGap + digitsWidth) * battery;
            gap = tight ? 1.5f : Math.max(2, 3 * Math.min(signal, battery));
            padding = tight ? 0 : inset;
            float leftWifi = tight ? Math.min(1.5f, sw) : sw;
            float rightWifi = tight ? Math.min(1.5f, wb) : wb;
            float leftRat = tight ? Math.min(1.5f, sr) : sr;
            float rightRat = tight ? Math.min(1.5f, rb) : rb;
            float wlan = leftWifi + 17 * wifi + rightWifi;
            float cell = leftRat + RAT_WIDTH * rat + rightRat;
            slot = showType ? Math.max(wlan, cell) : wlan;
            wifiStart = leftWifi + (slot - wlan) / 2;
            ratStart = leftRat + (slot - cell) / 2;
        }

        float width(boolean network) {
            return signalWidth + (network ? slot : gap) + batteryWidth + padding;
        }

        /** 按信号右侧的可见留白对齐左侧系统图标。系统图标槽和用户边距均已由父布局计入。 */
        float leadingPadding(boolean network, boolean wlan, float density, float height,
                             float nativeInsetPx, float marginPx, float defaultMarginPx) {
            float next = !network ? gap : wlan ? wifiStart + WIFI_INSET * wifi : ratStart;
            float slack = (19f - (3 * BAR_STEP + BAR_WIDTH)) * signal;
            float target = Math.min(6 * density, (next + slack) * pixelScale(network, density, height));
            float desired = Math.max(density, target + marginPx - defaultMarginPx);
            return Math.max(0, desired - nativeInsetPx - marginPx);
        }

        float height(boolean network) {
            float middle = network ? Math.max(13 * wifi, showType ? 14 * rat : 0) : 0;
            return Math.max(middle, Math.max(15 * signal, 13 * battery));
        }

        float pixelScale(boolean network, float density, float height) {
            return Math.min(density, height / height(network));
        }
    }

    boolean hasNetwork(int net, boolean airplane, String type) {
        return net == SbGlyph.NET_WIFI || (net == SbGlyph.NET_CELL && !airplane
                && showType && type != null && !type.isEmpty());
    }

    static int defaultScale(String key) {
        return "all".equals(key) ? 90 : 100;
    }

    private static float scale(BiFunction<String, String, String> get, String key) {
        return value(get, key, defaultScale(key), 70, 130) / 100;
    }

    private static float gap(BiFunction<String, String, String> get, String key, float left, float right) {
        float base = Math.max(2.5f, Math.min(5, 1.75f * (left + right)));
        return Math.max(1, base + value(get, key, 0, -3, 10));
    }

    private static int weight(BiFunction<String, String, String> get, String key, int def) {
        int w = Math.round(value(get, key, def, def == 0 ? 0 : 100, 900));
        return w == 0 ? 0 : Math.max(100, w);
    }

    private static boolean enabled(BiFunction<String, String, String> get, String key, boolean def) {
        return "1".equals(get.apply(PREFIX + key, def ? "1" : "0").trim());
    }

    private static float value(BiFunction<String, String, String> get, String key, int def, int min, int max) {
        return SbGlyph.number(get.apply(PREFIX + key, Integer.toString(def)), def, min, max);
    }
}
