package io.github.luze0y.fucsuperx;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Host-only tests; no Android runtime or connected device is used. */
public final class HostRegressionTest {
    private static int checks;

    public static void main(String[] args) {
        radiusSettings();
        alignment();
        notificationDate();
        wifiStyles();
        restartResults();
        sharePack();
        targetRules();
        versioning();
        System.out.println("PASS: " + checks + " host regression assertions");
    }

    private static void notificationDate() {
        for (String br : new String[]{"\n", "\r", "\r\n", "\u0085", "\u2028", "\u2029"}) {
            String source = "12月25日" + br + "星期五";
            NcHeader.DateText date = NcHeader.DateText.render(null, source, true, "");
            check(date.rendered().equals("12月25日 星期五"), "join date and weekday");
            date = NcHeader.DateText.render(date, date.rendered(), true, "农历十一月十七");
            date = NcHeader.DateText.render(date, date.rendered(), true, "农历十一月十七");
            check(date.rendered().equals("12月25日 星期五 · 农历十一月十七"), "one lunar suffix");
            check(NcHeader.DateText.render(date, date.rendered(), false, "").rendered().equals(source),
                    "exact original on disable");
            date = NcHeader.DateText.render(date, "Sat\n26 Dec", true, "");
            check(date.rendered().equals("Sat 26 Dec"), "new date and locale");
            check(NcHeader.DateText.render(date, date.rendered(), false, "").rendered().equals("Sat\n26 Dec"),
                    "restore latest SystemUI update");
        }
    }

    private static void radiusSettings() {
        equal(34, RecentsConfig.DEFAULT_RADIUS, "default radius");
        equal(80, RecentsConfig.MAX_RADIUS, "maximum radius");
        for (String invalid : new String[]{null, "", " ", "invalid", "NaN", "Infinity", "-Infinity"}) {
            equal(34, RecentsConfig.radius(invalid), "invalid radius uses default: " + invalid);
        }
        for (int value = 0; value <= 80; value++) {
            equal(value, RecentsConfig.radius(String.valueOf(value)), "radius round trip");
        }
        equal(40, RecentsConfig.radius("40"), "previously saved radius is retained");
        equal(34, RecentsConfig.radius(" 34 "), "whitespace");
        equal(34, RecentsConfig.radius("33.5"), "rounding");
        equal(0, RecentsConfig.radius("-1"), "lower clamp");
        equal(80, RecentsConfig.radius("1000"), "upper clamp");
        for (int mode = -2; mode <= 4; mode++) {
            check(RecentsConfig.cardMode(mode) == (mode == 0 || mode == 1), "card mode scope");
        }
        equal(102, RecentsConfig.pixels(34, 3f), "density conversion");
        equal(0, RecentsConfig.pixels(-8, 3f), "pixel lower clamp");
        equal(240, RecentsConfig.pixels(90, 3f), "pixel upper clamp");
        for (float density : new float[]{0f, -1f, Float.NaN, Float.POSITIVE_INFINITY}) {
            equal(34, RecentsConfig.pixels(34, density), "invalid density fallback");
        }
    }

    private static void alignment() {
        equal(0, SbAlignment.offsetDp(true, 0), "zero manual offset keeps measured center");
        equal(4, SbAlignment.offsetDp(true, 4), "manual offset remains additive");
        equal(-4, SbAlignment.offsetDp(true, -4), "manual offset can move above measured center");
        for (int manual = -16; manual <= 16; manual++) {
            equal(manual, SbAlignment.offsetDp(true, manual), "full manual range");
            equal(0, SbAlignment.offsetDp(false, manual), "anchor disabled keeps official offset");
        }
        equal(120, SbAlignment.anchorCenter(120, 130, 140, 150, 160), "visible icon content center has priority");
        equal(130, SbAlignment.anchorCenter(Float.NaN, 130, 140, 150, 160), "battery center fallback");
        equal(140, SbAlignment.anchorCenter(Float.NaN, Float.NaN, 140, 150, 160), "clock content fallback");
        equal(150, SbAlignment.anchorCenter(Float.NaN, Float.NaN, Float.NaN, 150, 160), "icon row fallback");
        equal(160, SbAlignment.anchorCenter(Float.NaN, Float.NaN, Float.NaN, Float.NaN, 160), "bar fallback");
        check(Float.isNaN(SbAlignment.anchorCenter(Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN)),
                "missing center remains unavailable");
        equal(118, SbAlignment.contentCenter(100, 40, 4, 8), "content center excludes asymmetric padding");
        equal(120, SbAlignment.contentCenter(100, 40, 0, 0), "unpadded content center");
        equal(120, SbAlignment.islandBudget(120, -12), "negative margin cannot overlap the island");
        equal(108, SbAlignment.islandBudget(120, 12), "positive margin reserves room");
        equal(0, SbAlignment.islandBudget(8, 12), "narrow budget is nonnegative");
        check(Float.isNaN(SbAlignment.contentCenter(100, 0, 0, 0)), "unlaid-out view has no center");
        float[] iconCenters = {131, 119, 121, 126};
        equal(123.5f, SbAlignment.median(iconCenters, iconCenters.length), "median rejects asymmetric icon outlier");
        equal(94, SbAlignment.targetCenter(true, 100, 0, 24, 40, 0, -6),
                "anchored center applies manual offset without view-height clamping");
        equal(30, SbAlignment.targetCenter(false, 100, 0, 40, 20, 0, 6),
                "official layout retains bottom boundary when anchor is off");
        equal(10, SbAlignment.targetCenter(false, -100, 0, 40, 20, 0, 6), "official top boundary");
        equal(12, SbAlignment.targetCenter(false, 100, 0, 24, 40, 0, 0), "oversize view fallback");
        for (int manual = -16; manual <= 16; manual++) {
            float expected = 35 + 3 * manual;
            equal(expected, SbAlignment.targetCenter(true, 35, 0, 48, 40, 0, 3 * manual),
                    "content keeps full manual pixel range");
            equal(expected, SbAlignment.targetCenter(true, 35, 0, 48, 24, 3, 3 * manual),
                    "glass and content share one anchored center");
        }
    }

    private static void wifiStyles() {
        SbWifiGeometry.Style[] styles = SbWifiGeometry.Style.values();
        equal(3, styles.length, "three Wi-Fi styles");
        equal(3, SbWifiGeometry.Style.ROUNDED.bands, "rounded Wi-Fi bands");
        equal(3, SbWifiGeometry.Style.XIAOMI.bands, "Xiaomi Wi-Fi bands");
        equal(4, SbWifiGeometry.Style.VIVO.bands, "VIVO four-band geometry");
        equal(1, SbWifiGeometry.Style.read("xiaomi").ordinal(), "case-insensitive persisted style");
        equal(0, SbWifiGeometry.Style.read("invalid").ordinal(), "invalid style falls back to rounded");
        equal(0, SbWifiGeometry.Style.read(null).ordinal(), "missing style falls back to rounded");
        equal(2, SbWifiGeometry.Style.read(" VIVO ").ordinal(), "persisted style accepts whitespace");
        equal(0, SbWifiGeometry.Style.VIVO.litBands(0), "no Wi-Fi signal bands");
        equal(1, SbWifiGeometry.Style.VIVO.litBands(1), "VIVO one signal level");
        equal(3, SbWifiGeometry.Style.VIVO.litBands(2), "VIVO two signal levels");
        equal(4, SbWifiGeometry.Style.VIVO.litBands(3), "VIVO three signal levels fill four bands");
        near(1.4142135f, SbWifiGeometry.Style.ROUNDED.aspect(), "rounded reference aspect ratio");
        near(1.3639967f, SbWifiGeometry.Style.XIAOMI.aspect(), "Xiaomi reference aspect ratio");
        near(1.3382612f, SbWifiGeometry.Style.VIVO.aspect(), "VIVO reference aspect ratio");
        float[][] radii = {{10.6f, 21.8f, 33f}, {11.8f, 23.9f, 36f}, {9.55f, 18.7f, 27.85f, 37f}};
        for (SbWifiGeometry.Style style : styles) {
            equal(0, style.litBands(-100), style + " lower signal clamp");
            equal(style.bands, style.litBands(100), style + " upper signal clamp");
            if (style.bands == 3) {
                for (int level = 0; level <= 3; level++) equal(level, style.litBands(level), "three-band signal level");
            }
            for (int band = 0; band < style.bands; band++) {
                GeometryProbe probe = new GeometryProbe();
                style.trace(band, probe);
                check(probe.closed && probe.operations >= 4 && !probe.invalid,
                        style + " band " + band + " has a finite closed outline");
                float radius = radii[style.ordinal()][band];
                near(-radius, probe.firstArc[0], style + " reference outer left");
                near(-radius, probe.firstArc[1], style + " reference outer top");
                near(radius, probe.firstArc[2], style + " reference outer right");
                near(radius, probe.firstArc[3], style + " reference outer bottom");
                float bend = (float) Math.toDegrees(style.corner / radius);
                near(style.rounded && band == 0 ? -130f : -90f - style.halfAngle + bend,
                        probe.firstArc[4], style + " reference arc start");
                near(style.rounded && band == 0 ? 80f : 2 * style.halfAngle - 2 * bend,
                        probe.firstArc[5], style + " reference arc sweep");
                equal(style.rounded ? (band == 0 ? 1 : 4) : (band == 0 ? 1 : 2),
                        probe.arcs, style + " reference arc count");
                equal(style.rounded && band == 0 ? 2 : 0, probe.cubics, style + " rounded base curves");
            }
        }
    }

    private static void restartResults() {
        equal(SysuiRestartResult.Kind.SUCCESS, SysuiRestartResult.fromExitCode(0), "successful restart");
        equal(SysuiRestartResult.Kind.ROOT_REQUIRED, SysuiRestartResult.fromExitCode(13), "non-root identity");
        equal(SysuiRestartResult.Kind.PROCESS_NOT_FOUND, SysuiRestartResult.fromExitCode(14), "missing SystemUI");
        equal(SysuiRestartResult.Kind.TIMEOUT, SysuiRestartResult.fromExitCode(-1), "root request timeout");
        equal(SysuiRestartResult.Kind.SU_UNAVAILABLE, SysuiRestartResult.fromExitCode(-2), "missing su binary");
        equal(SysuiRestartResult.Kind.INTERRUPTED, SysuiRestartResult.fromExitCode(-3), "interrupted wait");
        equal(SysuiRestartResult.Kind.COMMAND_FAILED, SysuiRestartResult.fromExitCode(1), "command failure is not mislabeled as root denial");
        equal(SysuiRestartResult.Kind.COMMAND_FAILED, SysuiRestartResult.fromExitCode(255), "unrecognized su failure stays explicit");
    }

    private static void sharePack() {
        String[][] section = Pack.KEYS[3];
        String key = "sb_capsule_wifi_style";
        equal("sb", Pack.section(key), "Wi-Fi style belongs to status-bar share group");
        equal("ROUNDED", section[60][1], "rounded is the shared default");
        java.util.Map<String, String> selected = new java.util.HashMap<>();
        selected.put(key, "XIAOMI");
        String code = Pack.encode(selected);
        check(code.contains("b61=XIAOMI"), "Wi-Fi style follows the gap");
        equal("XIAOMI", Pack.parse(code).values.get(key), "Wi-Fi style share-code round trip");
        equal("ROUNDED", Pack.parse(Pack.MAGIC).values.get(key), "old share codes receive rounded default");
        equal("sb_capsule_gap", section[59][0], "gap follows the iOS settings");
        equal(null, Pack.section("sb_capsule_center"), "anchor stays local");
        equal(null, Pack.section("sb_capsule_offset"), "manual offset stays local");
        equal(null, Pack.section(RecentsConfig.HIDE_CLEAR.substring("persist.land.".length())), "Recents stays outside shared settings");
    }

    private static final class GeometryProbe implements SbWifiGeometry.Sink {
        int operations;
        int arcs, cubics;
        float[] firstArc;
        boolean closed, invalid;
        private void values(float... xs) {
            operations++;
            for (float value : xs) invalid |= !Float.isFinite(value);
        }
        public void move(float x, float y) { values(x, y); }
        public void line(float x, float y) { values(x, y); }
        public void quad(float x1, float y1, float x2, float y2) { values(x1, y1, x2, y2); }
        public void cubic(float x1, float y1, float x2, float y2, float x3, float y3) {
            cubics++;
            values(x1, y1, x2, y2, x3, y3);
        }
        public void arc(float l, float t, float r, float b, float start, float sweep) {
            if (arcs++ == 0) firstArc = new float[]{l, t, r, b, start, sweep};
            values(l, t, r, b, start, sweep);
            invalid |= r <= l || b <= t;
        }
        public void close() { operations++; closed = true; }
    }

    private static void equal(Object expected, Object actual, String message) {
        check(java.util.Objects.equals(expected, actual), message + ": expected " + expected + ", got " + actual);
    }

    private static void near(float expected, float actual, String message) {
        check(Math.abs(expected - actual) < .0001f, message + ": expected " + expected + ", got " + actual);
    }

    private static void targetRules() {
        check(RecentsRules.accepts("corner", RecentsRules.CORNER, "get"), "fixed corner target");
        check(RecentsRules.accepts("bottom1", RecentsRules.ROOT + "actions.A", "a"), "one-argument target");
        check(RecentsRules.accepts("bottom2", RecentsRules.ROOT + "actions.B", "b"), "two-argument target");
        for (String[] invalid : new String[][]{
                {"corner", "com.example.TaskCornerRadius", "get"},
                {"corner", RecentsRules.ROOT + "util.sub.A", "get"},
                {"corner", RecentsRules.ROOT + "utility.A", "get"},
                {"bottom1", RecentsRules.ROOT + "util.A", "a"},
                {"unknown", RecentsRules.CORNER, "get"},
                {"corner", RecentsRules.CORNER, "<init>"},
                {"corner", RecentsRules.CORNER, "a|b"},
                {"corner", null, "get"},
                {"corner", RecentsRules.CORNER, null}}) {
            check(!RecentsRules.accepts(invalid[0], invalid[1], invalid[2]), "reject invalid target");
        }

        RecentsRules unique = new RecentsRules();
        offerCorner(unique, "A", "a", Modifier.PUBLIC | Modifier.STATIC);
        check(unique.unique().equals(Collections.singletonList("corner|" + RecentsRules.ROOT + "util.A|a")),
                "unique corner match");
        offerCorner(unique, "B", "b", Modifier.PUBLIC | Modifier.STATIC);
        check(unique.unique().isEmpty(), "ambiguous corner matches are skipped");

        RecentsRules excluded = new RecentsRules();
        for (int flag : new int[]{Modifier.ABSTRACT, Modifier.NATIVE, 0x40, 0x1000}) {
            offerCorner(excluded, "A", "a", Modifier.PUBLIC | Modifier.STATIC | flag);
        }
        check(excluded.unique().isEmpty(), "exclude abstract/native/bridge/synthetic methods");
        excluded.offer(RecentsRules.ROOT + "util.A", "a", Modifier.STATIC, "float",
                Arrays.asList("android.content.Context", "int"), Collections.emptySet(), "");
        check(excluded.unique().isEmpty(), "exclude missing call features");

        RecentsRules bottom = new RecentsRules();
        Set<String> calls = new HashSet<>(Arrays.asList("setVisibility", "setAlpha"));
        bottom.offer(RecentsRules.ROOT + "actions.A", "a", Modifier.PRIVATE, "void",
                Collections.singletonList("boolean"), calls, "BottomActions");
        bottom.offer(RecentsRules.ROOT + "actions.B", "b", Modifier.PRIVATE, "void",
                Arrays.asList("boolean", "boolean"), calls, "relayoutBottomActions");
        List<String> matches = bottom.unique();
        equal(2, matches.size(), "independent bottom-action owners");
        bottom.offer(RecentsRules.ROOT + "actions.A", "c", Modifier.PRIVATE, "void",
                Arrays.asList("boolean", "boolean"), calls, "BottomActions");
        check(bottom.unique().equals(Collections.singletonList("bottom2|" + RecentsRules.ROOT + "actions.B|b")),
                "ambiguous bottom owner is skipped independently");
    }

    private static void versioning() {
        equal(0, Versioning.compare("v4.3.2", "4.3.2"), "v prefix");
        equal(0, Versioning.compare("4.3.2-preview.1", "4.3.2"), "fork suffix ignored");
        check(Versioning.compare("4.3.2-preview.1", "4.3.3") < 0, "future official release is newer");
        check(Versioning.compare("4.3.2-preview.1", "4.3.1") > 0, "previous official release is older");
        equal(0, Versioning.compare("4.3.2-preview.99", "4.3.2-preview.1"), "fork revisions share official version");
        check(Versioning.base(" v4.3.2-preview.1 ").equals("4.3.2"), "base version extraction");
        check(Versioning.base("preview").isEmpty(), "invalid version extraction");
    }

    private static void offerCorner(RecentsRules rules, String owner, String name, int flags) {
        rules.offer(RecentsRules.ROOT + "util." + owner, name, flags, "float",
                Arrays.asList("android.content.Context", "int"),
                new HashSet<>(Arrays.asList("getResources", "getDimension", "getFilletLevel")), "");
    }

    private static void equal(float expected, float actual, String message) {
        check(Float.compare(expected, actual) == 0, message + ": expected " + expected + ", got " + actual);
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
}
