package io.github.luze0y.fucsuperx;

/** Wi-Fi 扇面几何；坐标原点在下端，供 Android 绘制与电脑端回归测试共用。 */
final class SbWifiGeometry {
    static final String PROP_STYLE = "persist.land.sb_capsule_wifi_style";

    enum Style {
        ROUNDED(3, 33f, 40.4f, 6.8f, 4.4f, 0f, true),
        XIAOMI(3, 36f, 43f, 7.1f, 5f, 1.2f, false),
        VIVO(4, 37f, 42f, 4.7f, 4.45f, 1.05f, false);

        final int bands;
        final float radius, halfAngle, thickness, gap, corner;
        final boolean rounded;

        Style(int bands, float radius, float halfAngle, float thickness, float gap,
              float corner, boolean rounded) {
            this.bands = bands;
            this.radius = radius;
            this.halfAngle = halfAngle;
            this.thickness = thickness;
            this.gap = gap;
            this.corner = corner;
            this.rounded = rounded;
        }

        static Style read(String value) {
            if (value != null) {
                try { return valueOf(value.trim().toUpperCase(java.util.Locale.ROOT)); }
                catch (IllegalArgumentException ignored) { }
            }
            return ROUNDED;
        }

        float aspect() {
            return 2f * x(1f, rounded ? -45f : -90f + halfAngle);
        }

        int litBands(int level) {
            return Math.round(Math.max(0, Math.min(3, level)) * bands / 3f);
        }

        void trace(int index, Sink sink) {
            if (index < 0 || index >= bands) throw new IllegalArgumentException("Invalid Wi-Fi band");
            float outer = radius - (bands - 1 - index) * (thickness + gap);
            float inner = index == 0 ? 0f : outer - thickness;
            float start = -90f - halfAngle, end = -90f + halfAngle;
            if (rounded && index == 0) roundedBase(sink, outer);
            else if (rounded) roundBand(sink, outer, inner, start, end);
            else band(sink, outer, inner, start, end, corner);
        }
    }

    interface Sink {
        void move(float x, float y);
        void line(float x, float y);
        void quad(float x1, float y1, float x2, float y2);
        void cubic(float x1, float y1, float x2, float y2, float x3, float y3);
        void arc(float left, float top, float right, float bottom, float start, float sweep);
        void close();
    }

    private SbWifiGeometry() { }

    private static float x(float radius, float degrees) {
        return radius * (float) Math.cos(Math.toRadians(degrees));
    }

    private static float y(float radius, float degrees) {
        return radius * (float) Math.sin(Math.toRadians(degrees));
    }

    private static void circle(Sink sink, float radius, float start, float sweep) {
        sink.arc(-radius, -radius, radius, radius, start, sweep);
    }

    private static void cap(Sink sink, float radius, float angle, float halfWidth, float start) {
        float cx = x(radius, angle), cy = y(radius, angle);
        sink.arc(cx - halfWidth, cy - halfWidth, cx + halfWidth, cy + halfWidth, start, 180f);
    }

    private static void roundBand(Sink sink, float outer, float inner, float start, float end) {
        float mid = (outer + inner) / 2f, half = (outer - inner) / 2f;
        sink.move(x(outer, start), y(outer, start));
        circle(sink, outer, start, end - start);
        cap(sink, mid, end, half, end);
        circle(sink, inner, end, start - end);
        cap(sink, mid, start, half, start + 180f);
        sink.close();
    }

    private static void roundedBase(Sink sink, float radius) {
        float right = x(radius, -50f), top = y(radius, -50f);
        sink.move(-right, top);
        circle(sink, radius, -130f, 80f);
        sink.cubic(right + 1.2f, top + 1f, 1.65f, 0f, 0f, 0f);
        sink.cubic(-1.65f, 0f, -right - 1.2f, top + 1f, -right, top);
        sink.close();
    }

    private static void band(Sink sink, float outer, float inner, float start, float end, float corner) {
        float bend = (float) Math.toDegrees(corner / outer);
        sink.move(x(outer, start + bend), y(outer, start + bend));
        circle(sink, outer, start + bend, end - start - 2f * bend);
        sink.quad(x(outer, end), y(outer, end), x(outer - corner, end), y(outer - corner, end));
        if (inner > 0f) {
            float innerBend = (float) Math.toDegrees(corner / inner);
            sink.line(x(inner + corner, end), y(inner + corner, end));
            sink.quad(x(inner, end), y(inner, end), x(inner, end - innerBend), y(inner, end - innerBend));
            circle(sink, inner, end - innerBend, start - end + 2f * innerBend);
            sink.quad(x(inner, start), y(inner, start), x(inner + corner, start), y(inner + corner, start));
        } else {
            sink.line(x(corner, end), y(corner, end));
            sink.quad(0f, -y(corner, end), x(corner, start), y(corner, start));
        }
        sink.line(x(outer - corner, start), y(outer - corner, start));
        sink.quad(x(outer, start), y(outer, start), x(outer, start + bend), y(outer, start + bend));
        sink.close();
    }
}
