package io.github.luze0y.fucsuperx;

/** 多任务界面（com.bbk.launcher2 内的 com.vivo.recents 插件）配置键。 */
final class RecentsConfig {
    static final String HIDE_CLEAR = "persist.land.recents_hide_clear";
    static final String CORNER_ON = "persist.land.recents_corner";
    static final String CORNER_RADIUS = "persist.land.recents_corner_radius";
    static final int DEFAULT_RADIUS = 34;
    static final int MAX_RADIUS = 80;

    private RecentsConfig() {
    }

    static int radius(String raw) {
        try {
            float value = Float.parseFloat(raw == null ? "" : raw.trim());
            if (!Float.isFinite(value)) return DEFAULT_RADIUS;
            return Math.round(Math.max(0f, Math.min(MAX_RADIUS, value)));
        } catch (NumberFormatException ignored) {
            return DEFAULT_RADIUS;
        }
    }

    static boolean cardMode(int mode) {
        return mode == 0 || mode == 1;
    }

    static float pixels(int dp, float density) {
        if (!Float.isFinite(density) || density <= 0f) density = 1f;
        return Math.max(0, Math.min(MAX_RADIUS, dp)) * density;
    }
}
