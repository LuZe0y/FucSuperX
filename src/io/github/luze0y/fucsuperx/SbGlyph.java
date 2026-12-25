package io.github.luze0y.fucsuperx;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.graphics.Typeface;

import java.util.function.BiFunction;

/** 状态栏图标绘制，由 SystemUI 和设置页的预览共用。 */
final class SbGlyph {
    static final int NET_NONE = 0, NET_WIFI = 1, NET_CELL = 2;

    static final int VPN_UNKNOWN_ROUTE = 4;

    static int resolveVpnTransport(int observed, int defaultPhysical) {
        if (observed == NET_WIFI || observed == NET_CELL) return observed;
        if (observed == VPN_UNKNOWN_ROUTE && (defaultPhysical == NET_WIFI || defaultPhysical == NET_CELL)) {
            return defaultPhysical;
        }
        return NET_NONE;
    }

    /** Keep the native VPN indicator unless the current glyph can actually show its replacement. */
    static boolean hasVpnIndicator(int style, Layout layout, int network, String cellType) {
        if (network != NET_WIFI && (network != NET_CELL || cellType.isEmpty())) return false;
        if (style != 4 || layout == null) return true;
        Widget target = network == NET_WIFI ? Widget.WIFI : Widget.TYPE;
        return matchesVpnSlot(layout.top(), target) || matchesVpnSlot(layout.middle(), target)
                || matchesVpnSlot(layout.bottom(), target)
                || (layout.form() == Form.CAPSULE && matchesVpnSlot(layout.capsuleUpper(), target));
    }

    private static boolean matchesVpnSlot(Widget widget, Widget target) {
        return widget == Widget.AUTO_NET || widget == target;
    }

    static int vpnTint(int foreground) {
        int brightness = (299 * ((foreground >>> 16) & 255) + 587 * ((foreground >>> 8) & 255)
                + 114 * (foreground & 255)) / 1000;
        return (foreground & 0xff000000) | (brightness >= 128 ? 0x52c4ff : 0x0058b0);
    }
    private static final int GREEN = 0xFF34C759, AMBER = 0xFFFFB800, RED = 0xFFFF3B30, GOLD = 0xFFFFC83D;
    private static final float CAPSULE_RATIO = 2.16f;
    private static final float[] RING3_ANG = {34.5f, 11.5f, -11.5f, -34.5f}; // 自下而上 1→4 格
    private static final float[] PLANE_PTS = {0.50f, 0.00f, 0.57f, 0.07f, 0.57f, 0.37f, 0.98f, 0.60f, 0.98f, 0.71f, 0.57f, 0.57f,
            0.57f, 0.80f, 0.71f, 0.90f, 0.71f, 0.98f, 0.50f, 0.92f, 0.29f, 0.98f, 0.29f, 0.90f,
            0.43f, 0.80f, 0.43f, 0.57f, 0.02f, 0.71f, 0.02f, 0.60f, 0.43f, 0.37f, 0.43f, 0.07f};
    private static final float[] BOLT_PTS = {0.62f, 0f, 0.05f, 0.58f, 0.44f, 0.58f, 0.36f, 1f, 0.95f, 0.40f, 0.56f, 0.40f};

    enum Form { RING, CAPSULE, RECT, SIDE } // 正方形沿用 RECT 保存值，兼容旧参数包
    enum Widget { NONE, LEVEL, LEVEL_BOLT, AUTO_NET, WIFI, WIFI2, TYPE, SIGNAL, SIGNAL2, PLANE, BOLT }

    /** 电量衰减方向：起点为上/下，方向为顺/逆时针。AUTO 保持旧版默认行为。 */
    enum Drain {
        AUTO(false, true), DOWN(true, true), UP(false, true), CW(true, false), CCW(false, false);
        private final boolean topStart, clockwise;
        Drain(boolean topStart, boolean clockwise) { this.topStart = topStart; this.clockwise = clockwise; }
        boolean fromBottom() { return !topStart; }
        boolean clockwise() { return clockwise; }
        static Drain read(String value) {
            if (value == null) return AUTO;
            try { return Enum.valueOf(Drain.class, value.trim().toUpperCase(java.util.Locale.ROOT)); }
            catch (IllegalArgumentException e) { return AUTO; }
        }
    }

    static final int SLOT_SIZE_DEFAULT = 100, SLOT_SIZE_MIN = 50, SLOT_SIZE_MAX = 125;

    static final int CAPSULE_ROUNDNESS_DEFAULT = 60, CAPSULE_ROUNDNESS_MAX = 200;
    static final String CAPSULE_ROUNDNESS = "persist.land.sb_capsule_corner_roundness";

    // At 0% preserve the previous contour; shorten the flat-edge handles as roundness rises.
    static float capsuleCornerHandle(float roundness) {
        // Preserve the existing curve up to 100%. Beyond it, shorten the flat-edge
        // handle a little further while keeping it positive and all joins unchanged.
        return .50f - .0032f * Math.min(roundness, 100f)
                - .002f * Math.max(0f, Math.min(roundness, 140f) - 100f);
    }

    /** Quarter cap in normalized coordinates, split into two C2-joined cubics.
     * x goes outwards from the flat edge; y goes inwards towards the cap tip. */
    record CapsuleQuarter(float a, float b, float x, float y, float bx, float by, float cx, float cy) {
        static final float SPLIT = .15f;

        static CapsuleQuarter at(float amount) {
            float t = SPLIT, q = 1f - t, old = capsuleCornerHandle(140f);
            // Split the 140% cubic at t; these are the left segment's handles and endpoint.
            float a0 = t * old;
            float b0 = 2f * q * t * old + t * t;
            float y0 = t * t * t;
            float u = Math.max(0f, Math.min(1f, (amount - 140f) / (CAPSULE_ROUNDNESS_MAX - 140f)));
            float a = a0 + (.077f - a0) * u;
            float b = b0 + (.155f - b0) * u;
            float y = y0 + (.013f - y0) * u;
            float k = q / t;
            // Solve the remaining control points for equal first/second derivatives at the
            // split, a flat entry with zero curvature, and a vertical tangent at the tip.
            float x = t * t * (1f + 2f * k * (1f + k) * b - k * k * a);
            return new CapsuleQuarter(a, b, x, y, x + k * (x - b), (1f + k) * y,
                    1f, y / (t * t));
        }

        void append(Path p, float edge, float flat, float tipY, float sx, boolean reverse) {
            float tip = edge + sx, sy = tipY - flat;
            if (!reverse) {
                p.cubicTo(edge + sx * a, flat, edge + sx * b, flat, edge + sx * x, flat + sy * y);
                p.cubicTo(edge + sx * bx, flat + sy * by, tip, flat + sy * cy, tip, tipY);
            } else {
                p.cubicTo(tip, flat + sy * cy, edge + sx * bx, flat + sy * by, edge + sx * x, flat + sy * y);
                p.cubicTo(edge + sx * b, flat, edge + sx * a, flat, edge, flat);
            }
        }
    }

    record Layout(Form form, Widget top, Widget middle, Widget bottom,
                  float topScale, float middleScale, float bottomScale, float capsuleRoundness,
                  Widget capsuleUpper, float capsuleUpperScale) {
        static Layout read(BiFunction<String, String, String> get) {
            return new Layout(
                    readEnum(Form.RING, get.apply("persist.land.sb_capsule_form", "RING")),
                    readEnum(Widget.LEVEL, get.apply("persist.land.sb_capsule_zone_top", "LEVEL")),
                    readEnum(Widget.WIFI, get.apply("persist.land.sb_capsule_zone_mid", "WIFI")),
                    readEnum(Widget.SIGNAL, get.apply("persist.land.sb_capsule_zone_bot", "SIGNAL")),
                    readScale(get, "top"), readScale(get, "mid"), readScale(get, "bot"),
                    number(get.apply(CAPSULE_ROUNDNESS, Integer.toString(CAPSULE_ROUNDNESS_DEFAULT)),
                            CAPSULE_ROUNDNESS_DEFAULT, 0f, CAPSULE_ROUNDNESS_MAX),
                    readEnum(Widget.NONE, get.apply("persist.land.sb_capsule_zone_upper", "NONE")),
                    readScale(get, "upper"));
        }

        private static float readScale(BiFunction<String, String, String> get, String slot) {
            return number(get.apply("persist.land.sb_capsule_zone_" + slot + "_size", "100"),
                    SLOT_SIZE_DEFAULT, SLOT_SIZE_MIN, SLOT_SIZE_MAX) / 100f;
        }

        Layout withForm(Form form) {
            return new Layout(form, top, middle, bottom, topScale, middleScale, bottomScale, capsuleRoundness,
                    capsuleUpper, capsuleUpperScale);
        }

        boolean hasSignal() {
            return isSignal(top) || isSignal(middle) || isSignal(bottom)
                    || (form == Form.CAPSULE && isSignal(capsuleUpper));
        }

        boolean hasSecondaryWifi() {
            return top == Widget.WIFI2 || middle == Widget.WIFI2 || bottom == Widget.WIFI2
                    || (form == Form.CAPSULE && capsuleUpper == Widget.WIFI2);
        }

        private static boolean isSignal(Widget widget) {
            return widget == Widget.SIGNAL || widget == Widget.SIGNAL2;
        }

        private static <E extends Enum<E>> E readEnum(E fallback, String value) {
            if (value == null) return fallback;
            try {
                return Enum.valueOf(fallback.getDeclaringClass(), value.trim());
            } catch (IllegalArgumentException e) {
                return fallback;
            }
        }
    }

    static int style(String value) {
        if (value == null) return 1;
        return switch (value.trim()) {
            case "2" -> 2;
            case "3" -> 3;
            case "4" -> 4;
            case "5" -> IosLayout.STYLE;
            default -> 1;
        };
    }

    static float number(String value, float fallback, float min, float max) {
        if (value == null) return fallback;
        try {
            float parsed = Float.parseFloat(value.trim());
            return !Float.isFinite(parsed) ? fallback : Math.max(min, Math.min(max, parsed));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    static final class Data {
        int level = -1;
        boolean charging, quick, powerSave, airplane;
        boolean vpn, roaming;
        int net = NET_NONE, wifiArcs, wifi2 = -1;
        String cellType = "";
        int simCount;
        final int[] signal = new int[2];
    }

    private final Paint pNum = new Paint(Paint.ANTI_ALIAS_FLAG), pType = new Paint(Paint.ANTI_ALIAS_FLAG),
            pStroke = new Paint(Paint.ANTI_ALIAS_FLAG), pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect bounds = new Rect();
    private final RectF oval = new RectF();
    private final Path path = new Path(), progress = new Path();
    private final PathMeasure measure = new PathMeasure();
    private final float[] capsulePoint = new float[2];
    private final Matrix capsuleMatrix = new Matrix();
    private SweepGradient capsuleShader;
    private int capsuleFirst, capsuleLast;
    private float capsuleStop;
    private Data data;
    private int fg, style;
    private boolean colorful, showDualWifi, vpnPainted;
    private Layout layout;
    private CapsuleQuarter capsuleQuarter;
    private Drain drain = Drain.AUTO;
    private float r, sw, sd, capNum, width;
    private IosIcons ios;
    private float iosHeight, iosDensity;
    private boolean iosNetwork;

    private IosLayout.Row iosRow;

    void configureIos(IosLayout options, IosLayout.Row row, float height, float density, boolean network, float limit) {
        style = IosLayout.STYLE;
        if (ios == null) ios = new IosIcons();
        ios.configure(options);
        iosHeight = height;
        iosDensity = density;
        iosNetwork = network;
        iosRow = row;
        width = Math.max(0, Math.min(limit, row.width(network) * row.pixelScale(network, density, height)));
    }

    SbGlyph() {
        Typeface bold = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 700, false);
        pNum.setTypeface(bold);
        pType.setTypeface(bold);
        pNum.setFontFeatureSettings("tnum");
        pNum.setTextAlign(Paint.Align.LEFT);
        pType.setTextAlign(Paint.Align.CENTER);
        pStroke.setStyle(Paint.Style.STROKE);
        pStroke.setStrokeCap(Paint.Cap.ROUND);
    }

    void configure(float height, float diameter, float ringScale, float dotScale, int style, Layout layout,
                   boolean showDualWifi) {
        configure(height, diameter, ringScale, dotScale, style, layout, showDualWifi, Drain.AUTO);
    }

    void configure(float height, float diameter, float ringScale, float dotScale, int style, Layout layout,
                   boolean showDualWifi, Drain drain) {
        this.style = style == 4 && layout == null ? 1 : style;
        this.layout = layout;
        this.showDualWifi = showDualWifi;
        this.drain = drain == null ? Drain.AUTO : drain;
        float d = Math.min(diameter, height);
        pNum.setTextSize(d * 0.245f);
        pNum.getTextBounds("8", 0, 1, bounds);
        capNum = bounds.height();
        if (capNum > d * 0.22f) {
            pNum.setTextSize(pNum.getTextSize() * d * 0.22f / capNum);
            pNum.getTextBounds("8", 0, 1, bounds);
            capNum = bounds.height();
        }
        if (this.style == 4 && layout.form() == Form.CAPSULE) {
            capsuleQuarter = layout.capsuleRoundness() > 140f ? CapsuleQuarter.at(layout.capsuleRoundness()) : null;
            sw = d * 0.083f * ringScale;
            sd = d * 0.108f * dotScale;
            r = (d - Math.max(sw, sd)) / 2f;
            width = d * CAPSULE_RATIO;
            return;
        }
        sw = d * 0.068f * ringScale;
        sd = d * 0.068f * dotScale;
        r = Math.min((d - sw) / 2f, height / 2f - capNum * 0.56f);
        float multiplier = this.style == 4 && layout.form() == Form.SIDE ? 1.6f : 1f;
        width = (2f * r + sw) * multiplier;
    }

    float width() {
        return width;
    }

    boolean draw(Canvas c, float cx, float cy, Data data, int fg, boolean colorful) {
        vpnPainted = false;
        this.data = data;
        this.fg = fg;
        this.colorful = colorful;
        if (style == IosLayout.STYLE) {
            return ios != null && ios.draw(c, cx, cy, width, iosHeight, iosDensity, iosNetwork, iosRow, data, fg, litColor());
        }
        if (r <= 0f) return false;
        int track = (Math.round(Color.alpha(fg) * 0.3f) << 24) | (fg & 0xFFFFFF);
        switch (style) {
            case 2 -> drawRing2(c, cx, cy, track);
            case 3 -> drawRing3(c, cx, cy, track);
            case 4 -> drawCustom(c, cx, cy, track);
            default -> drawRing1(c, cx, cy, track);
        }
        return vpnPainted;
    }

    private int litColor() {
        if (!colorful) return fg;
        if (data.charging) return GREEN;
        if (data.powerSave) return AMBER;
        if (data.level >= 0 && data.level <= 20) return RED;
        return fg;
    }

    private void drawCustom(Canvas c, float cx, float cy, int track) {
        float d = 2f * r + sw;
        float fraction = Math.max(0f, Math.min(1f, data.level / 100f));
        int lit = litColor();
        pStroke.setStrokeWidth(sw);
        boolean bottomStart = drain.fromBottom();
        switch (layout.form()) {
            case RING -> drawBatteryRing(c, cx, cy, r, fraction, track, lit);
            case CAPSULE -> {
                drawCapsule(c, cx, cy, fraction, track, lit, bottomStart);
                return;
            }
            case RECT -> drawRoundedBattery(c, cx, cy, Math.min(r, 1.5f * sw), fraction, track, lit, bottomStart, layout.top() != Widget.NONE);
            case SIDE -> {
                float ringX = cx - width / 2f + d * 0.34f;
                drawBatteryRing(c, ringX, cy, r * 0.65f, fraction, track, lit);
                cx += d * 0.32f;
            }
        }
        float spacing = d * (layout.form() == Form.RING ? 0.25f : 0.27f);
        boolean pair = dualWifi() && !layout.hasSecondaryWifi();
        drawWidget(c, layout.top(), cx, cy - spacing, d, track, pair, false, layout.topScale());
        pair &= !usesPrimaryWifi(layout.top());
        drawWidget(c, layout.middle(), cx, cy, d, track, pair, false, layout.middleScale());
        pair &= !usesPrimaryWifi(layout.middle());
        drawWidget(c, layout.bottom(), cx, cy + spacing, d, track, pair, false, layout.bottomScale());
    }

    private void drawCapsule(Canvas c, float cx, float cy, float fraction, int track, int lit, boolean bottomStart) {
        float d = width / CAPSULE_RATIO;
        float halfStraight = (width - sw) / 2f - r;
        float top = cy - r, bottom = cy + r;
        Widget bottomWidget = layout.bottom();
        int sim = switch (bottomWidget) {
            case SIGNAL -> 0;
            case SIGNAL2 -> 1;
            default -> -1;
        };
        float padding = sw / 2f + d * 0.035f;
        float dot = sim >= 0 && sim < data.simCount ? Math.min(sd * layout.bottomScale(), (halfStraight - padding) / 2.75f) : 0f;
        float gap = dot > 0f ? dot * 2.75f + padding
                : sim >= 0 || bottomWidget == Widget.NONE ? 0f : Math.min(halfStraight, d * 0.28f * layout.bottomScale());
        Widget upperWidget = layout.capsuleUpper();
        int upperSim = switch (upperWidget) {
            case SIGNAL -> 0;
            case SIGNAL2 -> 1;
            default -> -1;
        };
        float upperDot = upperSim >= 0 && upperSim < data.simCount
                ? Math.min(sd * layout.capsuleUpperScale(), (halfStraight - padding) / 2.75f) : 0f;
        float upperGap = upperDot > 0f ? upperDot * 2.75f + padding
                : upperSim >= 0 || upperWidget == Widget.NONE ? 0f
                : Math.min(halfStraight, d * .28f * layout.capsuleUpperScale());

        drawCapsuleOutline(c, cx, top, bottom, halfStraight, gap, upperGap, fraction, track, lit, bottomStart);
        // 沿用已有槽位的保存值，上方移到右侧，中间移到左侧。
        boolean pair = dualWifi() && !layout.hasSecondaryWifi();
        drawWidget(c, layout.top(), cx + d * 0.47f, cy, d, track, pair, true, layout.topScale());
        pair &= !usesPrimaryWifi(layout.top());
        drawWidget(c, layout.middle(), cx - d * 0.47f, cy, d, track, pair, true, layout.middleScale());
        pair &= !usesPrimaryWifi(layout.middle());
        if (upperDot > 0f) {
            drawSignalDots(c, upperSim, cx, top, upperDot, upperDot * 1.5f, track);
        } else if (upperGap > 0f) {
            drawWidget(c, upperWidget, cx, top + d * .11f, d * .8f, track, pair, false,
                    layout.capsuleUpperScale());
        }
        pair &= !usesPrimaryWifi(upperWidget);
        if (dot > 0f) {
            drawSignalDots(c, sim, cx, bottom, dot, dot * 1.5f, track);
        } else if (gap > 0f) {
            drawWidget(c, bottomWidget, cx, bottom - d * 0.11f, d * 0.8f, track, pair, false, layout.bottomScale());
        }
    }

    private void drawCapsuleOutline(Canvas c, float cx, float top, float bottom, float halfStraight, float gap,
                                    float upperGap, float fraction, int track, int lit, boolean bottomStart) {
        float left = cx - halfStraight, right = cx + halfStraight;
        float cy = (top + bottom) * .5f;
        boolean onlyUpperGap = upperGap > 0f && gap == 0f;
        path.rewind();
        if (onlyUpperGap) {
            // One continuous contour: do not overlap two round caps at bottom center.
            path.moveTo(cx + upperGap, top);
            path.lineTo(right, top);
            capsuleEnd(right, top, bottom, cy, r, false);
            path.lineTo(left, bottom);
            capsuleEnd(left, top, bottom, cy, -r, true);
            path.lineTo(cx - upperGap, top);
        } else {
            // Clockwise from the left edge of the bottom gap.
            path.moveTo(cx - gap, bottom);
            path.lineTo(left, bottom);
            capsuleEnd(left, top, bottom, cy, -r, true);
            if (upperGap > 0f) {
                path.lineTo(cx - upperGap, top);
                path.moveTo(cx + upperGap, top);
            }
            path.lineTo(right, top);
            capsuleEnd(right, top, bottom, cy, r, false);
            path.lineTo(cx + gap, bottom);
            if (gap == 0f && upperGap == 0f) path.close();
        }

        // Rasterize the outline once. Drawing a second stroke over the track
        // compounds antialias coverage along both edges of the lit section.
        if (fraction <= 0f || fraction >= 1f || lit == track) {
            pStroke.setColor(fraction >= 1f ? lit : track);
            c.drawPath(path, pStroke);
            return;
        }
        boolean clockwise = drain.clockwise();
        measure.setPath(path, false);
        float length = measure.getLength();
        float firstLength = length;
        if (upperGap > 0f && measure.nextContour()) length += measure.getLength();
        measure.setPath(path, false);
        float distance = capsuleDistance(fraction, onlyUpperGap ? !bottomStart : bottomStart, clockwise);
        float position = length * distance;
        if (position > firstLength && upperGap > 0f && measure.nextContour()) position -= firstLength;
        if (!measure.getPosTan(position, capsulePoint, null)) {
            pStroke.setColor(track);
            c.drawPath(path, pStroke);
            return;
        }
        // The angle only selects colors. Progress is measured along the actual
        // visible contour, excluding the signal gap even when it is resized.
        // At half charge put the boundary on the axis, not through the cap of the gap.
        float stop = fraction == .5f ? .5f
                : capsuleColorStop(capsulePoint[0] - cx, capsulePoint[1] - cy, bottomStart);
        int first = clockwise ? lit : track, last = clockwise ? track : lit;
        if (capsuleShader == null || stop != capsuleStop || first != capsuleFirst || last != capsuleLast) {
            capsuleShader = new SweepGradient(0f, 0f, new int[]{first, first, last, last},
                    new float[]{0f, stop, stop, 1f});
            capsuleStop = stop;
            capsuleFirst = first;
            capsuleLast = last;
        }
        capsuleMatrix.setRotate(bottomStart ? 90f : -90f);
        capsuleMatrix.postTranslate(cx, cy);
        capsuleShader.setLocalMatrix(capsuleMatrix);
        pStroke.setColor(Color.WHITE); // Use the alpha of each shader color only.
        pStroke.setShader(capsuleShader);
        try {
            c.drawPath(path, pStroke);
        } finally {
            pStroke.setShader(null);
        }
    }

    private void capsuleEnd(float edge, float top, float bottom, float cy, float side, boolean left) {
        float first = left ? bottom : top, last = left ? top : bottom;
        if (capsuleQuarter == null) {
            float handle = side * capsuleCornerHandle(layout.capsuleRoundness());
            float tip = edge + side;
            path.cubicTo(edge + handle, first, tip, first, tip, cy);
            path.cubicTo(tip, last, edge + handle, last, edge, last);
        } else {
            capsuleQuarter.append(path, edge, first, cy, side, false);
            capsuleQuarter.append(path, edge, last, cy, side, true);
        }
    }

    static float capsuleDistance(float fraction, boolean bottomStart, boolean clockwise) {
        float offset = (bottomStart ? 0f : .5f) + (clockwise ? fraction : -fraction);
        return offset - (float) Math.floor(offset);
    }

    static float capsuleColorStop(float dx, float dy, boolean bottomStart) {
        double turns = Math.atan2(dy, dx) / (Math.PI * 2) - (bottomStart ? .25 : -.25);
        return (float) (turns - Math.floor(turns));
    }

    private void drawBatteryRing(Canvas c, float cx, float cy, float radius, float fraction, int track, int lit) {
        oval.set(cx - radius, cy - radius, cx + radius, cy + radius);
        arc(c, 270f, 630f, track);
        if (fraction > 0f) {
            float sweep = 360f * fraction;
            arc(c, drain.clockwise() ? 270f : 270f - sweep, drain.clockwise() ? 270f + sweep : 270f, lit);
        }
    }

    /** 电量沿圆角方框轮廓点亮：支持上/下起点、顺/逆时针与顶部槽位缺口。 */
    private void drawRoundedBattery(Canvas c, float cx, float cy, float corner, float fraction, int track, int lit,
                                    boolean bottomStart, boolean topSlot) {
        float half = (width - sw) / 2f;
        float left = cx - half, right = cx + half;
        float top = cy - r, bottom = cy + r;
        float diameter = 2f * corner;
        float gapW = topSlot ? Math.min(half * 1.6f, (2f * r + sw) * 0.4f) : 0f;
        float halfGap = gapW / 2f;
        path.rewind();
        if (gapW > 0f) {
            // Open the contour at the top gap, starting on its right edge and going clockwise.
            path.moveTo(cx + halfGap, top);
            path.lineTo(right - corner, top);
            path.arcTo(right - diameter, top, right, top + diameter, 270f, 90f, false);
            path.lineTo(right, bottom - corner);
            path.arcTo(right - diameter, bottom - diameter, right, bottom, 0f, 90f, false);
            path.lineTo(left + corner, bottom);
            path.arcTo(left, bottom - diameter, left + diameter, bottom, 90f, 90f, false);
            path.lineTo(left, top + corner);
            path.arcTo(left, top, left + diameter, top + diameter, 180f, 90f, false);
            path.lineTo(cx - halfGap, top);
        } else {
            // Closed contour starting at bottom center.
            path.moveTo(cx, bottom);
            path.lineTo(left + corner, bottom);
            path.arcTo(left, bottom - diameter, left + diameter, bottom, 90f, 90f, false);
            path.lineTo(left, top + corner);
            path.arcTo(left, top, left + diameter, top + diameter, 180f, 90f, false);
            path.lineTo(right - corner, top);
            path.arcTo(right - diameter, top, right, top + diameter, 270f, 90f, false);
            path.lineTo(right, bottom - corner);
            path.arcTo(right - diameter, bottom - diameter, right, bottom, 0f, 90f, false);
            path.close();
        }
        pStroke.setColor(track);
        c.drawPath(path, pStroke);
        if (fraction <= 0f) return;
        if (fraction >= 1f || lit == track) {
            pStroke.setColor(lit);
            c.drawPath(path, pStroke);
            return;
        }
        measure.setPath(path, false);
        float length = measure.getLength(), litLength = length * fraction;
        boolean clockwise = drain.clockwise();
        boolean gap = gapW > 0f;
        // Without a gap, path[0] is bottom center and path[length/2] is top center.
        // With a top gap, path[0] is the gap's right edge and path[length/2] is bottom center.
        float start = gap
                ? (bottomStart ? length / 2f : (clockwise ? 0f : length))
                : (bottomStart ? 0f : length / 2f);
        progress.rewind();
        if (clockwise) {
            float end = start + litLength;
            if (end <= length) {
                measure.getSegment(start, end, progress, true);
            } else {
                measure.getSegment(start, length, progress, true);
                measure.getSegment(0f, end - length, progress, gap);
            }
        } else {
            float begin = start - litLength;
            if (begin >= 0f) {
                measure.getSegment(begin, start, progress, true);
            } else if (gap) {
                measure.getSegment(0f, start, progress, true);
                measure.getSegment(length + begin, length, progress, true);
            } else {
                // Draw the wrapped part first so the second segment joins at bottom center.
                measure.getSegment(length + begin, length, progress, true);
                if (start > 0f) measure.getSegment(0f, start, progress, false);
            }
        }
        pStroke.setColor(lit);
        c.drawPath(progress, pStroke);
    }

    private static boolean usesPrimaryWifi(Widget widget) {
        return widget == Widget.WIFI || widget == Widget.AUTO_NET;
    }

    private void drawWidget(Canvas c, Widget widget, float x, float y, float d, int track, boolean pair,
                            boolean capsuleSide, float scale) {
        if (widget == Widget.NONE) return;
        // Scale the whole glyph (including text, strokes and paired Wi-Fi) around its slot center.
        if (scale == 1f) {
            drawWidgetContent(c, widget, x, y, d, track, pair, capsuleSide);
            return;
        }
        int saved = c.save();
        c.scale(scale, scale, x, y);
        try {
            drawWidgetContent(c, widget, x, y, d, track, pair, capsuleSide);
        } finally {
            c.restoreToCount(saved);
        }
    }

    private void drawWidgetContent(Canvas c, Widget widget, float x, float y, float d, int track,
                                   boolean pair, boolean capsuleSide) {
        float size = d * (capsuleSide ? 0.52f : 0.20f);
        float primaryWifiSize = capsuleSide && pair ? size * 0.8f : size;
        float wifiStroke = capsuleSide ? 0.2f : 0.18f;
        switch (widget) {
            case NONE -> {}
            case LEVEL -> {
                if (capsuleSide) drawNumberInZone(c, x, y, d, true, false);
                else drawNumber(c, x, y, false);
            }
            case LEVEL_BOLT -> drawNumberInZone(c, x, y, d, capsuleSide, true);
            case AUTO_NET -> {
                if (data.net == NET_WIFI) {
                    drawPrimaryWifi(c, x, y, primaryWifiSize, wifiStroke, track, pair);
                } else if (data.net == NET_CELL && !data.cellType.isEmpty()) {
                    drawWidgetType(c, x, y, d, capsuleSide);
                } else if (data.airplane) {
                    fillPlane(c, x - size / 2f, y - size / 2f, size, size);
                }
            }
            case WIFI -> {
                if (data.net == NET_WIFI) drawPrimaryWifi(c, x, y, primaryWifiSize, wifiStroke, track, pair);
            }
            case WIFI2 -> {
                if (dualWifi()) wifiAt(c, x, y, size, wifiStroke, data.wifi2, track, false);
            }
            case TYPE -> {
                if (!data.cellType.isEmpty()) drawWidgetType(c, x, y, d, capsuleSide);
            }
            case SIGNAL -> drawSignal(c, 0, x, y, size, track);
            case SIGNAL2 -> drawSignal(c, 1, x, y, size, track);
            case PLANE -> {
                if (data.airplane) fillPlane(c, x - size / 2f, y - size / 2f, size, size);
            }
            case BOLT -> {
                if (!data.charging) return;
                float w = size * 0.6f;
                float boltX = x - (data.quick ? w * 0.775f : w / 2f);
                drawBolts(c, boltX, y - size / 2f, w, size);
            }
        }
    }

    private void drawWidgetType(Canvas c, float x, float y, float d, boolean capsuleSide) {
        typeAt(c, data.cellType, x, y, d * (capsuleSide ? 0.53f : 0.23f), 1f,
                d * (capsuleSide ? 0.72f : 0.49f));
    }

    private void drawSignal(Canvas c, int sim, float x, float y, float size, int track) {
        if (sim >= data.simCount) return;
        float dot = switch (layout.form()) {
            case RING -> Math.min(sd, size * 0.5f);
            case CAPSULE -> Math.min(sd, size * 0.21f);
            default -> sd;
        };
        float step = dot * (layout.form() == Form.RING ? 1.35f : 1.65f);
        if (layout.form() != Form.SIDE) {
            drawSignalDots(c, sim, x, y, dot, step, track);
            return;
        }
        for (int i = 0; i < 4; i++) {
            float dotX = x + (i - 1.5f) * step;
            pFill.setColor(i < data.signal[sim] ? fg : track);
            float h = dot + (size - dot) * i / 3f;
            float bottom = y + size / 2f;
            c.drawRoundRect(dotX - dot / 2f, bottom - h, dotX + dot / 2f, bottom,
                    dot / 2f, dot / 2f, pFill);
        }
    }

    private void drawSignalDots(Canvas c, int sim, float x, float y, float dot, float step, int track) {
        for (int i = 0; i < 4; i++) {
            pFill.setColor(i < data.signal[sim] ? fg : track);
            c.drawCircle(x + (i - 1.5f) * step, y, dot / 2f, pFill);
        }
    }

    /** 只有连着 Wi-Fi 时才显示副 Wi-Fi。 */
    private boolean dualWifi() {
        return showDualWifi && data.net == NET_WIFI && data.wifi2 >= 0;
    }

    private void drawPrimaryWifi(Canvas c, float x, float y, float size, float stroke, int track, boolean pair) {
        if (!pair) {
            wifiAt(c, x, y, size, stroke, data.wifiArcs, track, true);
            return;
        }
        float main = size * 0.82f, second = size * 0.46f, halfGap = size * 0.07f;
        // 每个图标宽约为半径的 √2 倍，按两者的实际宽度居中。
        wifiAt(c, x - second * 0.7071f - halfGap, y, main, stroke, data.wifiArcs, track, true);
        wifiAt(c, x + main * 0.7071f + halfGap, y, second, stroke, data.wifi2, track, false);
    }

    private void fillPlane(Canvas c, float x, float y, float w, float h) {
        planePath(x, y, w, h);
        pFill.setColor(fg);
        c.drawPath(path, pFill);
    }

    /**
     * 样式 2：第一层电量环（15° 起顺时针经底部到 230°），里面第二 / 三层为卡 1 / 卡 2 的信号环（84°~219°，每环 4 段，
     * 自下而上 1→4 格）；主图标在圆心右上，副 Wi-Fi 压在右上开口。尺寸见 docs/design/ring_style2_t4。
     */
    private void drawRing2(Canvas c, float cx, float cy, int track) {
        float D = 2f * r + sw;
        oval.set(cx - r, cy - r, cx + r, cy + r);
        pStroke.setStrokeWidth(sw);
        float s = 15f, e = 230f;
        arc(c, s, e, track);
        if (data.level > 0) { float q = (e - s) * Math.min(1f, data.level / 100f); arc(c, drain.clockwise() ? s : e - q, drain.clockwise() ? s + q : e, litColor()); }
        drawNumber(c, cx, cy - r, true);

        float iy = cy - D * 0.026f;
        if (data.net == NET_WIFI) {
            wifiAt(c, cx + D * 0.152f, iy, D * 0.44f, 0.18f, data.wifiArcs, track, true);
        } else if (data.net == NET_CELL) {
            String t = data.cellType;
            if (!t.isEmpty()) typeAt(c, t, cx + D * 0.126f, iy, D * 0.429f, 0.92f, D * 0.5f);
        } else if (data.airplane) {
            float w = D * 0.535f, h = D * 0.48f;
            fillPlane(c, cx + D * 0.029f - w / 2f, cy - D * 0.032f - h / 2f, w, h);
        } // Wi-Fi 与移动数据都没有连接：留空
        if (dualWifi()) wifiAt(c, cx + D * 0.35f, cy - D * 0.33f, D * 0.15f, 0.18f, data.wifi2, track, false);

        if (data.airplane) { // 飞行模式不画信号环；连着 Wi-Fi 时小飞机放在左下
            if (data.net == NET_WIFI) {
                float ps = D * 0.24f;
                fillPlane(c, cx - D * 0.165f - ps / 2f, cy + D * 0.171f - ps / 2f, ps, ps);
            }
            return;
        }
        float ssw = sd * 0.85f, gap = D * 0.068f * 0.35f;
        float r1 = r - sw / 2f - gap - ssw / 2f, r2 = r1 - ssw - gap;
        pStroke.setStrokeWidth(ssw);
        int sims = Math.min(data.simCount, data.signal.length);
        for (int i = 0; i < sims; i++) {
            float rr = i == 0 ? r1 : r2;
            if (rr <= 0f) continue;
            int lv = data.signal[i];
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr);
            float g = (float) Math.toDegrees(ssw * 1.6f / rr); // 段间可见空隙 0.6 × 线宽（圆头各伸出半个线宽）
            float seg = (219f - 84f - 3f * g) / 4f;
            for (int k = 0; k < 4; k++) {
                float a0 = 84f + k * (seg + g);
                arc(c, a0, a0 + seg, k < lv ? fg : track);
            }
        }
        pStroke.setStrokeWidth(sw);
    }

    /**
     * 样式 3：电量圆环只在顶部为电量数字留缺口；两组信号点排成左右对称的括号形（左卡 1、右卡 2）。
     * 双 Wi-Fi 时副 Wi-Fi 在主 Wi-Fi 正下方、大小为主图标 1/2；飞行模式 + Wi-Fi 对角对称
     * （有副 Wi-Fi 时同样挂在主图标下方）。尺寸见 docs/design/ring_style3_t4。
     */
    private void drawRing3(Canvas c, float cx, float cy, int track) {
        float D = 2f * r + sw;
        float g = arcGap();
        float s = 270f + g, e = 630f - g;
        oval.set(cx - r, cy - r, cx + r, cy + r);
        pStroke.setStrokeWidth(sw);
        arc(c, s, e, track);
        if (data.level > 0) { float q = (e - s) * Math.min(1f, data.level / 100f); arc(c, drain.clockwise() ? s : e - q, drain.clockwise() ? s + q : e, litColor()); }
        drawNumber(c, cx, cy - r, true);

        boolean two = dualWifi();
        float a3 = D * 0.3125f;
        if (data.net == NET_WIFI) {
            // 副 Wi-Fi 在主 Wi-Fi 正下方，大小为主图标的 1/2（wifiAt 图标高度 = size，中心在 iy）。
            // 主图标保持单 Wi-Fi 时的位置（圆心），副图标往下挂，避开顶部电量数字
            float ms = a3, ss = ms / 2f, gap = ms * 0.11f;
            float mx = cx, my = cy;
            if (data.airplane) { // 飞行模式 + Wi-Fi：主图标右上、飞机左下，对角对称
                mx = cx + D * 0.108f;
                my = cy - D * 0.108f;
            }
            wifiAt(c, mx, my, ms, 0.2f, data.wifiArcs, track, true);
            if (two) wifiAt(c, mx, my + ms / 2f + gap + ss / 2f, ss, 0.2f, data.wifi2, track, false);
            if (data.airplane) {
                float ps = 0.25f * D;
                // 有副 Wi-Fi 时飞机再往左让一点，避免和副图标左端相碰
                float px = cx - (two ? 0.135f : 0.108f) * D, py = cy + 0.108f * D;
                fillPlane(c, px - ps / 2f, py - ps / 2f, ps, ps);
            }
        } else if (data.net == NET_CELL) {
            String t = data.cellType;
            if (!t.isEmpty()) typeAt(c, t, cx, cy, D * 0.282f, 1f, D * 0.5f);
        } else if (data.airplane) {
            float ps = a3 * 1.15f;
            fillPlane(c, cx - ps / 2f, cy - ps / 2f, ps, ps);
        } // Wi-Fi 与移动数据都没有连接：留空
        if (data.airplane) return; // 飞行模式不画信号点

        float dot = sd * 1.31f, da = D * 0.456f, de = D * 0.1125f;
        int sims = Math.min(data.simCount, data.signal.length);
        for (int i = 0; i < sims; i++) {
            int lv = data.signal[i];
            float ccx = cx + (i == 0 ? de : -de); // 左组弧心在右、右组弧心在左，呈括号形
            for (int k = 0; k < 4; k++) {
                double t = Math.toRadians(i == 0 ? 180f - RING3_ANG[k] : RING3_ANG[k]);
                pFill.setColor(k < lv ? fg : track);
                c.drawCircle(ccx + da * (float) Math.cos(t), cy + da * (float) Math.sin(t), dot / 2f, pFill);
            }
        }
    }

    /** Wi-Fi 图标：扇形 + 两道弧，中心 (ix, iy)，size 为最外弧半径，线宽 size × wsK。 */
    private void wifiAt(Canvas c, float ix, float iy, float size, float wsK, int arcs, int track, boolean primary) {
        int active = primary && data.vpn && data.net == NET_WIFI ? vpnTint(fg) : fg;
        // Keep the VPN indicator visible even at the lowest signal level.
        int litArcs = active != fg ? Math.max(1, arcs) : arcs;
        float ws = size * wsK, oy = iy + size * 0.5f;
        float a1 = size * 0.34f, a2 = size * 0.66f - ws / 2f, a3c = size - ws / 2f;
        path.reset();
        path.moveTo(ix, oy);
        oval.set(ix - a1, oy - a1, ix + a1, oy + a1);
        path.arcTo(oval, 225f, 90f);
        path.close();
        pFill.setColor(litArcs >= 1 ? active : track);
        c.drawPath(path, pFill);
        if (active != fg && (active >>> 24) != 0 && size > 0f && !c.quickReject(
                ix - size, iy - size, ix + size, iy + size)) vpnPainted = true;
        pStroke.setStrokeWidth(ws);
        oval.set(ix - a2, oy - a2, ix + a2, oy + a2);
        arc(c, 225f, 315f, litArcs >= 2 ? active : track);
        oval.set(ix - a3c, oy - a3c, ix + a3c, oy + a3c);
        arc(c, 225f, 315f, litArcs >= 3 ? active : track);
        pStroke.setStrokeWidth(sw);
    }

    /** Measure the ink at a large size so rounding at status-bar scale cannot shift the suffix. */
    static boolean draw5GA(Canvas c, Paint paint, Rect box, float x, float y, float size, float maxW) {
        paint.setTextSize(100f);
        paint.getTextBounds("G", 0, 1, box);
        float height = box.height();
        float baseline = height / 2 - box.bottom;
        float main = paint.measureText("5G");
        paint.getTextBounds("A", 0, 1, box);
        float ratio = (height * 2 / 3) / Math.max(1, box.height());
        float suffix = paint.measureText("A") * ratio;
        float suffixBaseline = height / 2 - box.bottom * ratio;
        float total = main + suffix;
        float scale = Math.min(size / 100f, maxW / Math.max(1f, total));
        if (height <= 0 || scale <= 0) return false;
        float halfW = total * scale / 2, halfH = height * scale / 2;
        if (c.quickReject(x - halfW, y - halfH, x + halfW, y + halfH)) return false;
        int saved = c.save();
        c.translate(x, y);
        c.scale(scale, scale);
        c.drawText("5G", -suffix / 2, baseline, paint);
        paint.setTextSize(100f * ratio);
        c.drawText("A", main / 2, suffixBaseline, paint);
        c.restoreToCount(saved);
        return true;
    }

    /** 网络制式文字，以 (x, y) 为中心；宽度超过 maxW 时缩小字号。 */
    private void typeAt(Canvas c, String t, float x, float y, float size, float scaleX, float maxW) {
        pType.setTextScaleX(scaleX);
        int active = data.vpn && data.net == NET_CELL ? vpnTint(fg) : fg;
        pType.setColor(active);
        if ("5GA".equals(t)) {
            if (draw5GA(c, pType, bounds, x, y, size, maxW) && active != fg && (active >>> 24) != 0)
                vpnPainted = true;
            pType.setTextScaleX(1f);
            return;
        }
        pType.setTextSize(size);
        float w = pType.measureText(t);
        if (w > maxW && w > 0) pType.setTextSize(size * maxW / w);
        pType.getTextBounds(t, 0, t.length(), bounds);
        c.drawText(t, x, y + bounds.height() / 2f, pType);
        float baseline = y + bounds.height() / 2f;
        float halfWidth = pType.measureText(t) / 2f;
        if (active != fg && (active >>> 24) != 0 && !bounds.isEmpty() && !c.quickReject(
                x - halfWidth, baseline + bounds.top, x + halfWidth, baseline + bounds.bottom)) vpnPainted = true;
        pType.setTextScaleX(1f);
    }

    /**
     * 电量数字 + 充电闪电，字形竖直中心在 numCy。圆环在数字两侧的缺口由 {@link #arcGap} 留出（环端为圆头），
     * 这里不再用 CLEAR 抠字形外轮廓——那样环端会被切成字形的形状，不圆滑。
     */
    private void drawNumber(Canvas c, float cx, float numCy, boolean includeBolt) {
        String num = data.level < 0 ? "" : String.valueOf(data.level);
        if (!num.isEmpty()) {
            boolean bolt = includeBolt && data.charging;
            float numW = pNum.measureText(num);
            float boltH = capNum * 1.2f, boltW = boltH * 0.6f, boltGap = capNum * 0.16f;
            float boltsW = data.quick ? boltW * 1.55f : boltW;
            float groupW = numW + (bolt ? boltGap + boltsW : 0);
            float x = cx - groupW / 2f, base = numCy + capNum / 2f;
            pNum.setColor(fg);
            c.drawText(num, x, base, pNum);
            if (bolt) {
                drawBolts(c, x + numW + boltGap, numCy - boltH / 2f, boltW, boltH);
            }
        }
    }

    private void drawNumberInZone(Canvas canvas, float x, float y, float diameter, boolean capsuleSide,
                                  boolean includeBolt) {
        float width = numGroupW(includeBolt);
        if (width <= 0f || capNum <= 0f) return;
        boolean ring = layout.form() == Form.RING;
        float maxWidth = diameter * (capsuleSide ? 0.72f : ring ? 0.42f : 0.64f);
        float maxHeight = diameter * (capsuleSide ? 0.44f : ring ? 0.16f : 0.22f);
        float height = capNum * (includeBolt && data.charging ? 1.2f : 1f);
        float fit = Math.min(maxWidth / width, maxHeight / height);
        if (!capsuleSide) fit = Math.min(1f, fit);
        int saved = canvas.save();
        canvas.scale(fit, fit, x, y);
        drawNumber(canvas, x, y, includeBolt);
        canvas.restoreToCount(saved);
    }

    private void drawBolts(Canvas c, float x, float y, float w, float h) {
        pFill.setColor(colorful ? GREEN : fg);
        boltPath(x, y, w, h);
        c.drawPath(path, pFill);
        if (data.quick) {
            pFill.setColor(GOLD);
            boltPath(x + w * 0.55f, y, w, h);
            c.drawPath(path, pFill);
        }
    }

    /** 电量数字 + 充电闪电的总宽度（没有电量时为 0）。 */
    private float numGroupW(boolean includeBolt) {
        if (data.level < 0) return 0f;
        float numW = pNum.measureText(String.valueOf(data.level));
        float boltH = capNum * 1.2f, boltW = boltH * 0.6f, boltGap = capNum * 0.16f;
        float boltsW = !data.charging ? 0 : data.quick ? boltW * 1.55f : boltW;
        return numW + (includeBolt && data.charging ? boltGap + boltsW : 0);
    }

    /** 样式 1：整圈电量（底部留缺口放信号点），顶部电量数字压在环上，环内为当前网络。 */
    private void drawRing1(Canvas c, float cx, float cy, int track) {
        int lit = litColor();

        // 底部：信号点，每张卡一排，压在圆环底部的缺口里
        int rows = data.airplane ? 0 : Math.min(data.simCount, data.signal.length);
        float dot = sd, step = dot * 1.8f, rowD = dot * 1.05f;
        // 信号点上移：两排时最下面一排的下沿与圆环外沿齐平；一排时下沿落在圆环中线
        float dotY = rows == 2 ? cy + r + sw / 2f - rowD - dot / 2f : cy + r - dot / 2f;
        // 飞行模式：连着 Wi-Fi 时飞机放在信号点位置、环内照常画 Wi-Fi；没有 Wi-Fi 时飞机放进环中心
        float rin = r - sw * 1.3f;
        boolean planeBottom = data.airplane && data.net == NET_WIFI;
        float plane = planeBottom ? sw * 4.4f : rin * 1.45f;
        float gb = planeBottom ? deg((plane * 0.5f + sw * 0.9f) / r)
                : rows == 0 ? 20f : deg((1.5f * step + dot / 2f + sw * 1.3f) / r);

        // 外圈：整圈（除底部缺口、顶部电量数字缺口）表示电量
        float s = 90f + gb, e = 450f - gb;
        oval.set(cx - r, cy - r, cx + r, cy + r);
        pStroke.setStrokeWidth(sw);
        gapArc(c, s, e, 270f, arcGap(), data.level <= 0 ? 0f : Math.min(1f, data.level / 100f), track, lit, drain.clockwise());

        drawNumber(c, cx, cy - r, true);

        // 环内：当前网络
        float ri = r - sw * 1.3f;
        if (data.net == NET_CELL) {
            if (!data.cellType.isEmpty()) drawType(c, data.cellType, cx, cy, ri);
        } else if (data.net == NET_WIFI) {
            drawPrimaryWifi(c, cx, cy, ri * 1.3f / 1.414f, 0.2f, track, dualWifi());
        } else if (data.airplane) {
            pFill.setColor(fg);
            planePath(cx - plane / 2f, cy - plane / 2f, plane);
            c.drawPath(path, pFill);
        } // Wi-Fi 与移动数据都没有连接：环内留空

        if (planeBottom) { // 下沿与圆环外沿齐平
            pFill.setColor(fg);
            planePath(cx - plane / 2f, cy + r + sw / 2f - plane, plane);
            c.drawPath(path, pFill);
        }
        for (int row = 0; row < rows; row++) {
            float y = dotY + (rows == 2 ? (row == 0 ? -rowD : rowD) : 0f);
            int on = data.signal[row];
            for (int i = 0; i < 4; i++) {
                pFill.setColor(i < on ? fg : track);
                c.drawCircle(cx + (i - 1.5f) * step, y, dot / 2f, pFill);
            }
        }
    }

    /** 机头朝上的飞机（边长 s 的正方形内）。 */
    private void planePath(float x, float y, float s) {
        planePath(x, y, s, s);
    }

    /** 机头朝上的飞机（宽 w、高 h 的矩形内）。 */
    private void planePath(float x, float y, float w, float h) {
        path.reset();
        path.moveTo(x + PLANE_PTS[0] * w, y + PLANE_PTS[1] * h);
        for (int i = 2; i < PLANE_PTS.length; i += 2) path.lineTo(x + PLANE_PTS[i] * w, y + PLANE_PTS[i + 1] * h);
        path.close();
    }

    private float deg(float sin) {
        return (float) Math.toDegrees(Math.asin(Math.max(0f, Math.min(1f, sin))));
    }

    private void arc(Canvas c, float from, float to, int color) {
        if (to - from < 0.5f) return;
        pStroke.setColor(color);
        c.drawArc(oval, from, to - from, false, pStroke);
    }

    /**
     * 顶部电量数字两侧给圆环留的半缺口角度（度）：数字半宽 + 1.2 倍线宽，圆头伸出半个线宽后仍留约 0.7 倍线宽空隙。
     * 没有电量数字时为 0（不留缺口）。
     */
    private float arcGap() {
        if (data.level < 0) return 0f;
        return deg((numGroupW(true) / 2f + sw * 1.2f) / r);
    }

    /**
     * 在 [s, e] 上画圆环，并在 mid ± half 处断开（两端都是圆头）。电量按可见长度换算，
     * 点亮部分从 s 起，越过缺口后接着在另一段继续。
     */
    private void gapArc(Canvas c, float s, float e, float mid, float half, float frac, int track, int lit, boolean clockwise) {
        boolean gap = half > 0f && mid - half > s && mid + half < e;
        float vis = gap ? (e - s) - 2f * half : e - s;
        float p = clockwise ? s + vis * frac : e - vis * frac;
        if (gap && clockwise && p > mid - half) p += 2f * half;
        if (gap && !clockwise && p < mid + half) p -= 2f * half;
        if (gap) {
            arc(c, s, mid - half, track); arc(c, mid + half, e, track);
            if (frac > 0f) {
                if (clockwise) { arc(c, s, Math.min(mid - half, p), lit); arc(c, mid + half, Math.min(e, p), lit); }
                else { arc(c, Math.max(mid + half, p), e, lit); arc(c, Math.max(s, p), mid - half, lit); }
            }
        } else {
            arc(c, s, e, track);
            if (frac > 0f) arc(c, clockwise ? s : Math.max(s, p), clockwise ? Math.min(e, p) : e, lit);
        }
    }

    private void boltPath(float x, float y, float w, float h) {
        path.reset();
        path.moveTo(x + BOLT_PTS[0] * w, y + BOLT_PTS[1] * h);
        for (int i = 2; i < BOLT_PTS.length; i += 2) path.lineTo(x + BOLT_PTS[i] * w, y + BOLT_PTS[i + 1] * h);
        path.close();
    }

    private void drawType(Canvas c, String t, float cx, float cy, float ri) {
        typeAt(c, t, cx, cy, ri * .95f, 1f, ri * 1.55f);
    }
}
