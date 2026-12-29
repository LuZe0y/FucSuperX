package io.github.luze0y.fucsuperx;

import java.lang.reflect.Field;
import java.util.AbstractList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 仅扩展当前 PhoneStatusBarView 的位移名单。系统先写 mTopPackage，再在切应用和
 * onTimeTick 时查询该名单。按需附加当前包，不收集应用列表，也不接管计时或改写轨迹。
 */
final class SbBurnIn {
    static final String PROP_ON = "persist.land.sb_burn_in";
    static final String PROP_MODE = "persist.land.sb_burn_in_mode";
    static final String PROP_PKGS = "persist.land.sb_burn_in_pkgs";
    static final String ALL = "all", CUSTOM = "custom";

    private final Object bar;
    private final Field packages, top, step;
    private final List<?> original;
    private final int[][] path;
    private final int minX, maxX;
    private boolean active;
    private boolean allApps;
    private final Set<String> selected = new HashSet<>();
    private final List<Object> expanded = new AbstractList<>() {
        @Override public boolean contains(Object value) {
            return original.contains(value) || (value instanceof String pkg && pkg.equals(extraPackage()));
        }

        @Override public int size() {
            return original.size() + (extraPackage() == null ? 0 : 1);
        }

        @Override public Object get(int index) {
            if (index == original.size()) {
                String extra = extraPackage();
                if (extra != null) return extra;
            }
            return original.get(index);
        }
    };

    SbBurnIn(Object bar, Object contents) throws ReflectiveOperationException {
        this.bar = bar;
        Class<?> type = bar.getClass();
        type.getDeclaredMethod("onTimeTick");
        packages = field(type, "mAvailablePackages");
        top = field(type, "mTopPackage");
        step = field(type, "mLocationNum");
        if (contents == null || field(type, "mSbContents").get(bar) != contents
                || packages.getType() != List.class || top.getType() != String.class
                || step.getType() != int.class || !(packages.get(bar) instanceof List<?> apps)
                || !(field(type, "updateLocation").get(bar) instanceof int[][] points) || points.length == 0) {
            throw new IllegalArgumentException("Unexpected status bar movement fields");
        }
        int left = 0, right = 0;
        for (int[] point : points) {
            if (point == null || point.length != 2) throw new IllegalArgumentException("Invalid movement path");
            left = Math.min(left, point[0]);
            right = Math.max(right, point[0]);
        }
        minX = left;
        maxX = right;
        original = apps;
        path = points;
    }

    /** 原子岛固定在屏幕上，按轨迹最靠近岛的一步预留空间，避免每分钟反复折叠图标。 */
    float islandAdjustment(float currentX, boolean rtl) {
        return active ? (rtl ? maxX : minX) - currentX : 0f;
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field f = type.getDeclaredField(name);
        if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) throw new NoSuchFieldException(name);
        f.setAccessible(true);
        return f;
    }

    private String extraPackage() {
        try {
            String pkg = (String) top.get(bar);
            return pkg != null && !pkg.isEmpty() && !original.contains(pkg)
                    && (allApps || selected.contains(pkg)) ? pkg : null;
        } catch (IllegalAccessException ignored) {
            return null;
        }
    }

    /** 仅在退出扩展范围且当前位置仍由系统轨迹产生时，通知调用方归零。 */
    boolean configure(boolean enabled, String mode, String packagesCsv, float x, float y) throws IllegalAccessException {
        Object current = packages.get(bar);
        boolean wasExtra = current == expanded && extraPackage() != null;
        allApps = !CUSTOM.equals(mode);
        selected.clear();
        if (enabled && !allApps) {
            for (String part : packagesCsv.split(",")) {
                String pkg = part.trim();
                if (!pkg.isEmpty()) selected.add(pkg);
            }
        }
        boolean extend = enabled && (allApps || !selected.isEmpty());
        if (extend && current == original) packages.set(bar, expanded);
        if (!extend && current == expanded) packages.set(bar, original);
        active = packages.get(bar) == expanded;
        if (!wasExtra || (active && extraPackage() != null)) return false;
        int count = step.getInt(bar);
        if (count <= 0) return false;
        int[] last = path[(count - 1) % path.length];
        step.setInt(bar, 0);
        return x == last[0] && y == last[1];
    }
}
