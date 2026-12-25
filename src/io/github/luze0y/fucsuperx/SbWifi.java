package io.github.luze0y.fucsuperx;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

/** 三种 Wi-Fi 样式的缓存轮廓；所有槽位及锁屏使用同一入口。 */
final class SbWifi {
    private static final Path[][] PATHS = paths();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private static Path[][] paths() {
        SbWifiGeometry.Style[] styles = SbWifiGeometry.Style.values();
        Path[][] result = new Path[styles.length][];
        for (SbWifiGeometry.Style style : styles) {
            Path[] bands = result[style.ordinal()] = new Path[style.bands];
            for (int i = 0; i < bands.length; i++) {
                PathSink sink = new PathSink();
                style.trace(i, sink);
                bands[i] = sink.path;
            }
        }
        return result;
    }

    void draw(Canvas canvas, float cx, float cy, float size, int level,
              SbWifiGeometry.Style style, int active, int track) {
        if (!Float.isFinite(size) || size <= 0f) return;
        int saved = canvas.save();
        try {
            float scale = size / style.radius;
            canvas.translate(cx, cy + size / 2f);
            canvas.scale(scale, scale);
            Path[] bands = PATHS[style.ordinal()];
            int lit = style.litBands(level);
            for (int i = 0; i < bands.length; i++) {
                paint.setColor(i < lit ? active : track);
                canvas.drawPath(bands[i], paint);
            }
        } finally {
            canvas.restoreToCount(saved);
        }
    }

    private static final class PathSink implements SbWifiGeometry.Sink {
        final Path path = new Path();
        public void move(float x, float y) { path.moveTo(x, y); }
        public void line(float x, float y) { path.lineTo(x, y); }
        public void quad(float x1, float y1, float x2, float y2) { path.quadTo(x1, y1, x2, y2); }
        public void cubic(float x1, float y1, float x2, float y2, float x3, float y3) {
            path.cubicTo(x1, y1, x2, y2, x3, y3);
        }
        public void arc(float l, float t, float r, float b, float start, float sweep) {
            path.arcTo(l, t, r, b, start, sweep, false);
        }
        public void close() { path.close(); }
    }
}
