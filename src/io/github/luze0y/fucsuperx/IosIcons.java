package io.github.luze0y.fucsuperx;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Typeface;

/** Shared by the top bar, keyguard and preview. Coordinates are in dp around the row's midline. */
final class IosIcons {
    private static final float CELL_RADIUS = 2.8f;
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint digits = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect bounds = new Rect();
    private final Path path = new Path();
    private final Path chargeBolt = new Path();
    private final Path chargeGap = new Path();
    private IosLayout layout;
    private int lastLevel = -2;
    private String levelText = "";

    IosIcons() {
        ink.setStrokeCap(Paint.Cap.ROUND);
        label.setTextAlign(Paint.Align.CENTER);
        digits.setTextAlign(Paint.Align.CENTER);
        digits.setFontFeatureSettings("tnum");
        buildChargeBolt();
    }

    private void buildChargeBolt() {
        // The tips meet the top and bottom of the 24.5 x 12.8 dp body.
        chargeBolt.moveTo(13.8f, -6.2f);
        chargeBolt.quadTo(14.65f, -6.85f, 14.4f, -5.85f);
        chargeBolt.lineTo(12.85f, -1.15f);
        chargeBolt.lineTo(16.05f, -1.15f);
        chargeBolt.quadTo(16.85f, -1.15f, 16.35f, -.45f);
        chargeBolt.lineTo(10.7f, 6.2f);
        chargeBolt.quadTo(9.85f, 6.85f, 10.1f, 5.85f);
        chargeBolt.lineTo(11.65f, 1.15f);
        chargeBolt.lineTo(8.45f, 1.15f);
        chargeBolt.quadTo(7.65f, 1.15f, 8.15f, .45f);
        chargeBolt.close();

        // Cut through both the fill and the frame, leaving the real status-bar background visible.
        Paint mask = new Paint(Paint.ANTI_ALIAS_FLAG);
        mask.setStyle(Paint.Style.FILL_AND_STROKE);
        mask.setStrokeJoin(Paint.Join.ROUND);
        mask.setStrokeWidth(2.2f);
        mask.getFillPath(chargeBolt, chargeGap);
    }

    void configure(IosLayout next) {
        if (layout == next) return;
        if (layout == null || layout.ratWeight != next.ratWeight)
            label.setTypeface(Typeface.create(Typeface.DEFAULT, next.ratWeight, false));
        if (layout == null || layout.batteryWeight != next.batteryWeight)
            digits.setTypeface(Typeface.create(Typeface.DEFAULT, next.batteryWeight, false));
        layout = next;
    }

    boolean draw(Canvas c, float cx, float cy, float width, float height, float density,
                 boolean network, IosLayout.Row row, SbGlyph.Data d, int fg, int fill) {
        if (width <= 0 || height <= 0 || layout == null) return false;
        float full = row.width(network);
        float scale = Math.min(width / full, row.pixelScale(network, density, height));
        if (scale <= 0) return false;
        float room = Math.max(0, (height - row.height(network) * scale) / 2);
        int save = c.save();
        c.translate(cx - full * scale / 2, cy + Math.max(-room, Math.min(room, layout.offset * density)));
        c.scale(scale, scale);
        int track = dim(fg);
        int part = c.save();
        c.scale(layout.signal, layout.signal);
        if (d.airplane) {
            plane(c, fg);
        } else {
            boolean dual = d.simCount > 1;
            bars(c, d.simCount == 0 ? 0 : d.signal[0], dual, fg, track);
            if (dual) dots(c, d.signal[1], 5.1f, fg, track);
            if (row.showR && d.roaming) text(c, label, "R", 23, 0, 8, 6, fg);
        }
        c.restoreToCount(part);
        boolean visible = network && layout.hasNetwork(d.net, d.airplane, d.cellType);
        float start = row.signalWidth;
        if (visible) {
            part = c.save();
            if (d.net == SbGlyph.NET_WIFI) {
                c.translate(start + row.wifiStart, 0);
                c.scale(layout.wifi, layout.wifi);
                wifi(c, d.wifiArcs, fg, track, d.vpn);
            } else {
                c.translate(start + row.ratStart, 0);
                c.scale(layout.rat, layout.rat);
                int color = d.vpn ? SbGlyph.vpnTint(fg) : fg;
                if ("5GA".equals(d.cellType)) {
                    label.setColor(color);
                    SbGlyph.draw5GA(c, label, bounds, IosLayout.RAT_WIDTH / 2, 0, 14.5f, IosLayout.RAT_WIDTH);
                } else {
                    text(c, label, d.cellType, IosLayout.RAT_WIDTH / 2, 0, 14.5f, IosLayout.RAT_WIDTH, color);
                }
            }
            c.restoreToCount(part);
        }
        c.translate(start + (network ? row.slot : row.gap), 0);
        c.scale(layout.battery, layout.battery);
        battery(c, d, fg, fill, row);
        c.restoreToCount(save);
        return visible && d.vpn;
    }

    private static int dim(int color) {
        return (color & 0xffffff) | (Math.round((color >>> 24) * .30f) << 24);
    }

    private void bars(Canvas c, int level, boolean dual, int fg, int track) {
        if (level <= 0) {
            dots(c, 0, dual ? -2.4f : 0, fg, track);
            return;
        }
        float bottom = dual ? 1.7f : 6;
        for (int i = 0; i < 4; i++) {
            ink.setColor(i < level ? fg : track);
            float left = i * IosLayout.BAR_STEP;
            float h = 4.2f + i * (dual ? 1.2f : 2.6f);
            c.drawRoundRect(left, bottom - h, left + IosLayout.BAR_WIDTH, bottom, 1.6f, 1.6f, ink);
        }
    }

    private void dots(Canvas c, int level, float y, int fg, int track) {
        for (int i = 0; i < 4; i++) {
            ink.setColor(i < level ? fg : track);
            c.drawCircle(1.8f + IosLayout.BAR_STEP * i, y, 1.7f, ink);
        }
    }

    private void plane(Canvas c, int fg) {
        ink.setColor(fg);
        path.rewind();
        path.moveTo(9.5f, -7);
        path.quadTo(11, -7, 11, -2.5f);
        path.lineTo(17, 1); path.lineTo(17, 2.5f); path.lineTo(11, 1);
        path.lineTo(10.6f, 5); path.lineTo(13, 6.6f); path.lineTo(13, 7.5f);
        path.lineTo(9.5f, 6.8f); path.lineTo(6, 7.5f); path.lineTo(6, 6.6f);
        path.lineTo(8.4f, 5); path.lineTo(8, 1); path.lineTo(2, 2.5f);
        path.lineTo(2, 1); path.lineTo(8, -2.5f); path.quadTo(8, -7, 9.5f, -7);
        path.close();
        c.drawPath(path, ink);
    }

    private void wifi(Canvas c, int arcs, int fg, int track, boolean vpn) {
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(IosLayout.WIFI_STROKE);
        for (int i = 3; i >= 2; i--) {
            float r = i == 3 ? IosLayout.WIFI_RADIUS : 6.4f;
            ink.setColor(arcs >= i ? fg : track);
            c.drawArc(8.5f - r, 5.9f - r, 8.5f + r, 5.9f + r, 229, 82, false, ink);
        }
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(fg);
        c.drawArc(5.1f, 2.5f, 11.9f, 9.3f, 218, 104, true, ink);
        if (vpn) {
            ink.setColor(SbGlyph.vpnTint(fg));
            ink.setStyle(Paint.Style.STROKE);
            ink.setStrokeWidth(1.2f);
            c.drawCircle(15, 2.1f, 1.45f, ink);
            c.drawLine(14, 3.2f, 11.3f, 5.9f, ink);
            c.drawLine(12.1f, 5.1f, 13, 6, ink);
            ink.setStyle(Paint.Style.FILL);
        }
    }

    // Use the battery body's tint, independent of the charge level and colored progress.
    static int batteryTextColor(int body) {
        int brightness = ((body >>> 16) & 255) * 299 + ((body >>> 8) & 255) * 587 + (body & 255) * 114;
        return brightness >= 128000 ? 0xff000000 : 0xffffffff;
    }

    private void battery(Canvas c, SbGlyph.Data d, int fg, int fill, IosLayout.Row row) {
        boolean bolt = d.charging && layout.inlineBolt;
        if (row.outsideBolt) {
            bolt(c, 3.2f, fg);
            c.translate(7, 0);
        }
        if ((layout.insidePercent || layout.rightPercent) && lastLevel != d.level) {
            lastLevel = d.level;
            levelText = d.level < 0 ? "–" : Integer.toString(Math.min(100, d.level));
        }
        if (layout.rightPercent) {
            float center = IosLayout.BATTERY_WIDTH + row.digitsGap + row.digitsWidth / 2;
            text(c, digits, levelText, center, 0, 13.5f, row.digitsWidth, fg);
        }
        float fraction = Math.max(0, Math.min(100, d.level)) / 100f;
        boolean large = layout.largeBolt(d.charging);
        int save = 0;
        if (large) {
            save = c.save();
            c.clipOutPath(chargeGap);
        }
        // Back the entire label with one tint so its color never splits at the charge edge.
        int backing = (fg & 0xffffff) | (Math.round((fg >>> 24) * .60f) << 24);
        if (layout.outlineBattery) {
            outlineBattery(c, fg, fill, fraction, layout.insidePercent ? backing : 0);
        } else {
            classicBattery(c, fg, fill, fraction, layout.insidePercent ? backing : dim(fg));
        }
        if (large) {
            c.restoreToCount(save);
            ink.setColor(fg);
            c.drawPath(chargeBolt, ink);
        }
        if (!layout.insidePercent) return;
        if (layout.outlineBattery) {
            c.translate(12.25f, 0);
            c.scale(.82f, .82f);
            c.translate(-12.25f, 0);
        }
        int color = batteryTextColor(fg);
        text(c, digits, levelText, bolt ? 9 : 12.25f, 0, 11.3f, bolt ? 15 : 21, color);
        if (bolt) bolt(c, 19.7f, color);
    }

    private void classicBattery(Canvas c, int fg, int fill, float fraction, int backing) {
        ink.setColor(backing);
        c.drawRoundRect(0, -6.4f, 24.5f, 6.4f, 3.8f, 3.8f, ink);
        ink.setColor(dim(fg));
        c.drawRoundRect(25.4f, -2.3f, 27, 2.3f, .8f, .8f, ink);
        float edge = 24.5f * fraction;
        if (edge > 0) {
            int save = c.save();
            c.clipRect(0, -7, edge, 7);
            ink.setColor(fill);
            c.drawRoundRect(0, -6.4f, 24.5f, 6.4f, 3.8f, 3.8f, ink);
            c.restoreToCount(save);
        }
    }

    private void outlineBattery(Canvas c, int fg, int fill, float fraction, int backing) {
        // Keep the stroke inside the classic 24.5 x 12.8 dp footprint and leave a clear gap.
        ink.setColor((fg & 0xffffff) | (Math.round((fg >>> 24) * .36f) << 24));
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(.9f);
        c.drawRoundRect(.45f, -5.95f, 24.05f, 5.95f, 3.45f, 3.45f, ink);
        ink.setStyle(Paint.Style.FILL);
        c.drawArc(23.9f, -2, 27, 2, -90, 180, true, ink);
        if (backing != 0) {
            ink.setColor(backing);
            c.drawRoundRect(1.8f, -4.6f, 22.7f, 4.6f, CELL_RADIUS, CELL_RADIUS, ink);
        }
        if (fraction > 0) {
            float width = Math.max(.65f, 20.9f * fraction);
            float radius = Math.min(CELL_RADIUS, width / 2);
            ink.setColor(fill);
            c.drawRoundRect(1.8f, -4.6f, 1.8f + width, 4.6f, radius, CELL_RADIUS, ink);
        }
    }

    private void bolt(Canvas c, float x, int color) {
        ink.setColor(color);
        path.rewind();
        path.moveTo(x + 1.7f, -5.1f);
        path.lineTo(x - 3, .9f); path.lineTo(x - .5f, .9f);
        path.lineTo(x - 1.7f, 5.1f); path.lineTo(x + 3, -.9f); path.lineTo(x + .5f, -.9f);
        path.close();
        c.drawPath(path, ink);
    }

    private void text(Canvas c, Paint paint, String s, float x, float y, float size, float width, int color) {
        paint.setColor(color);
        paint.setTextSize(size);
        float w = paint.measureText(s);
        if (w > width) paint.setTextSize(size * width / w);
        paint.getTextBounds(s, 0, s.length(), bounds);
        c.drawText(s, x, y - bounds.exactCenterY(), paint);
    }
}
