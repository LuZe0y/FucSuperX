package io.github.luze0y.fucsuperx;

/** 状态栏锚定中轴：以实际原生图标布局中心为基准，手动微调作为独立偏移。 */
final class SbAlignment {
    private SbAlignment() {
    }

    /** 图标绘制区域优先；没有可见图标时依次回退到电池、时钟、图标行和状态栏内容区。 */
    static float anchorCenter(float iconsCenter, float batteryCenter, float clockCenter,
                              float rowCenter, float statusBarCenter) {
        if (Float.isFinite(iconsCenter)) return iconsCenter;
        if (Float.isFinite(batteryCenter)) return batteryCenter;
        if (Float.isFinite(clockCenter)) return clockCenter;
        if (Float.isFinite(rowCenter)) return rowCenter;
        if (Float.isFinite(statusBarCenter)) return statusBarCenter;
        return Float.NaN;
    }

    static float contentCenter(float top, float height, float paddingTop, float paddingBottom) {
        if (!Float.isFinite(top) || !Float.isFinite(height) || height <= 0f) return Float.NaN;
        float start = Math.max(0f, Math.min(height, paddingTop));
        float end = Math.max(start, height - Math.max(0f, paddingBottom));
        return top + (start + end) / 2f;
    }

    static float median(float[] centers, int count) {
        if (count <= 0) return Float.NaN;
        java.util.Arrays.sort(centers, 0, count);
        return count % 2 == 0 ? (centers[count / 2 - 1] + centers[count / 2]) / 2f : centers[count / 2];
    }

    /** 锚定时两个视图共用目标中心；关闭时保留官方的视图边界限制。 */
    static float targetCenter(boolean anchored, float center, float barTop, float barHeight,
                              float viewHeight, float inset, float manualPixels) {
        if (anchored) return center + manualPixels;
        float lo = barTop + inset + viewHeight / 2f;
        float hi = barTop + barHeight - inset - viewHeight / 2f;
        return lo > hi ? barTop + barHeight / 2f : Math.max(lo, Math.min(hi, center));
    }

    static float islandBudget(float available, float startGap) {
        return Math.max(0f, available - Math.max(0f, startGap));
    }

    static float offsetDp(boolean anchored, float manualDp) {
        return anchored ? manualDp : 0f;
    }
}
