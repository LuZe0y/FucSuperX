package io.github.luze0y.fucsuperx;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;

/** 时间、网速和温度的测量与绘制，供实际状态栏和设置预览共用。 */
final class SbReadouts {
    private final Paint clockPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint smallPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect bounds = new Rect();
    private float height, width, clockHeight, smallHeight;
    private boolean showClock, showSpeed, showTemp;

    SbReadouts() {
        Typeface sans = Typeface.create("sans-serif", Typeface.NORMAL);
        clockPaint.setTypeface(Typeface.create(sans, 500, false));
        smallPaint.setTypeface(Typeface.create(sans, 600, false));
        for (Paint paint : new Paint[]{clockPaint, smallPaint}) {
            paint.setFontFeatureSettings("tnum");
            paint.setTextAlign(Paint.Align.RIGHT);
        }
    }

    void configure(float height, float scale, boolean clock, boolean speed, boolean temp) {
        configure(height, scale, clock, speed, temp, false);
    }

    /**
     * 配置读数几何。compact 为 true（原子岛挤压档位）时收敛字号档位：
     * - 无右侧时间时，小字收敛至 0.21H（单窄胶囊含原生计时器下可稳定保留「网速 + 温度」）；
     * - 仅保留右侧时间时，时间字号收敛至 0.45H，避免隐藏温度或网速后反而放大变宽。
     */
    void configure(float height, float scale, boolean clock, boolean speed, boolean temp, boolean compact) {
        this.height = height;
        showClock = clock;
        showSpeed = speed;
        showTemp = temp;
        boolean both = speed && temp;
        boolean hasSmall = hasSmallText();
        float clockK = hasSmall ? 0.5f : (compact ? 0.45f : 0.6f);
        float smallK = clock ? 0.23f : (compact ? 0.21f : (both ? 0.27f : 0.32f));
        clockPaint.setTextSize(height * clockK * scale);
        smallPaint.setTextSize(height * smallK * scale);
        clockHeight = capHeight(clockPaint);
        smallHeight = capHeight(smallPaint);
        float maxStack = height * (clock ? (hasSmall ? 0.74f : 0.62f) : (both ? 0.7f : 0.42f));
        float stack = stackHeight();
        if (stack > maxStack) {
            float fit = maxStack / stack;
            clockPaint.setTextSize(clockPaint.getTextSize() * fit);
            smallPaint.setTextSize(smallPaint.getTextSize() * fit);
            clockHeight = capHeight(clockPaint);
            smallHeight = capHeight(smallPaint);
        }
        float clockWidth = clock ? clockPaint.measureText("88:88") : 0;
        float speedWidth = speed ? smallPaint.measureText("888 KB/s") : 0;
        float tempWidth = temp ? smallPaint.measureText("88.8°C") : 0;
        float smallWidth = clock ? speedWidth + tempWidth + (both ? height * 0.12f : 0)
                : Math.max(speedWidth, tempWidth);
        width = Math.max(clockWidth, smallWidth);
    }

    float width() {
        return width;
    }

    void draw(Canvas canvas, float right, float centerY, String time, String speed, String temp, int color) {
        draw(canvas, right, centerY, time, speed, temp, color, Float.NaN);
    }

    void draw(Canvas canvas, float right, float centerY, String time, String speed, String temp, int color,
              float singleBaseline) {
        clockPaint.setColor(color);
        smallPaint.setColor(color);
        float y = centerY - stackHeight() / 2f;
        if (!showClock) {
            if (showSpeed && showTemp) {
                drawFitted(canvas, speed, right, y + smallHeight, width);
                canvas.drawText(temp, right, y + 2 * smallHeight + rowGap(), smallPaint);
            } else if (hasSmallText()) {
                float baseline = Float.isNaN(singleBaseline) ? y + smallHeight : singleBaseline;
                drawFitted(canvas, showSpeed ? speed : temp, right, baseline, width);
            }
            return;
        }
        if (hasSmallText()) {
            float baseline = y + smallHeight;
            if (showSpeed && showTemp) {
                float offset = smallPaint.measureText(temp) + height * 0.12f;
                canvas.drawText(temp, right, baseline, smallPaint);
                drawFitted(canvas, speed, right - offset, baseline, width - offset);
            } else {
                drawFitted(canvas, showSpeed ? speed : temp, right, baseline, width);
            }
            y = baseline + rowGap();
        }
        canvas.drawText(time, right, y + clockHeight, clockPaint);
    }

    private void drawFitted(Canvas canvas, String text, float x, float y, float room) {
        if (room <= 0f || text == null || text.isEmpty()) return;
        float original = smallPaint.getTextSize();
        float measured = smallPaint.measureText(text);
        if (measured > room) smallPaint.setTextSize(original * room / measured);
        canvas.drawText(text, x, y, smallPaint);
        smallPaint.setTextSize(original);
    }

    private float capHeight(Paint paint) {
        paint.getTextBounds("8", 0, 1, bounds);
        return bounds.height();
    }

    private boolean hasSmallText() {
        return showSpeed || showTemp;
    }

    private float rowGap() {
        return height * 0.1f;
    }

    private float stackHeight() {
        if (showClock) return (hasSmallText() ? smallHeight + rowGap() : 0) + clockHeight;
        if (showSpeed && showTemp) return 2 * smallHeight + rowGap();
        return hasSmallText() ? smallHeight : 0;
    }
}
