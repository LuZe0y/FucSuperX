package io.github.luze0y.fucsuperx;

import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.SparseArray;
import android.view.DisplayCutout;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * 横屏通知中心分栏：原版把顶部时间日期（qs_frame）和通知列表（notification_stack_scroller）
 * 都放在屏幕中间同一列。横屏时改为一侧半屏放时间日期、另一侧半屏放通知（默认时间日期在左），通知从顶部开始排列。
 * 清除全部按钮移到时间下方；左右两栏与屏幕边缘的留白对称（按挖孔较宽的一侧）。
 * 只改这些控件的位置和宽度，不改内容与行为；竖屏不动。
 *   nc_land_split   1 开（默认）/ 0 关
 *   nc_land_side    left = 时间日期在左、通知在右（默认）/ right = 时间日期在右、通知在左
 */
final class NcLand {
    private static final String TAG = "FucSuperX";
    private static final String SYSUI = "com.android.systemui";
    private final XposedModule module;
    private volatile boolean on = true, clockRight;
    private Class<?> container;
    private int idContainer, idQs, idNs, idGuide, idClear, idStatusBarHeight;
    private static final int ID_CLOCK = 0x770b030d; // 插件 header_clock
    private final Map<ViewGroup, Integer> safeEdges = new WeakHashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());

    NcLand(XposedModule module) {
        this.module = module;
    }

    void install(ClassLoader cl) throws Throwable {
        load();
        Conf.subscribe(k -> {
            if (k != null && k.startsWith("nc_")) {
                main.post(() -> {
                    boolean wasOn = on, wasRight = clockRight;
                    load();
                    if (wasOn != on || (on && wasRight != clockRight)) {
                        for (ViewGroup group : safeEdges.keySet()) {
                            if (landscape(group)) requestConstraints(group);
                        }
                    }
                });
            }
        });
        container = cl.loadClass("com.android.systemui.shade.NotificationsQuickSettingsContainer");
        installConstraints(cl);
        // 清除按钮在 notification_panel 下、与容器同级：在面板布局后按时间位置重新摆放
        final Class<?> panel = cl.loadClass("com.android.systemui.shade.NotificationPanelView");
        Method pl = null;
        for (Class<?> k = panel; k != null && pl == null; k = k.getSuperclass()) {
            try {
                pl = k.getDeclaredMethod("onLayout", boolean.class, int.class, int.class, int.class, int.class);
            } catch (NoSuchMethodException ignored) {
            }
        }
        if (pl != null) {
            module.hook(pl).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                Object self = chain.getThisObject();
                if (panel.isInstance(self) && active((View) self)) placeClear((ViewGroup) self);
                return r;
            });
        }
        Class<?> nssl = cl.loadClass("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout");
        Method tp = nssl.getDeclaredMethod("updateTopPadding", float.class, boolean.class);
        module.hook(tp).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            View v = (View) chain.getThisObject();
            if (!active(v)) return chain.proceed();
            return chain.proceed(new Object[]{(float) topPadding(v), chain.getArg(1)});
        });
        Log.i(TAG, "nc land hooks installed, on=" + on);
    }

    static boolean landscape(View v) {
        return v.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private boolean active(View v) {
        return on && landscape(v);
    }

    private void installConstraints(ClassLoader cl) throws ReflectiveOperationException {
        Method attach = container.getDeclaredMethod("onAttachedToWindow");
        module.hook(attach).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            ViewGroup group = (ViewGroup) chain.getThisObject();
            if (idGuide == 0) {
                idContainer = group.getId();
                idGuide = group.getResources().getIdentifier("qs_edge_guideline", "id", SYSUI);
                idQs = group.getResources().getIdentifier("qs_frame", "id", SYSUI);
                idNs = group.getResources().getIdentifier("notification_stack_scroller", "id", SYSUI);
                idClear = group.getResources().getIdentifier("vivo_notification_clear_all", "id", SYSUI);
            }
            safeEdges.put(group, safeEdge(group.getRootWindowInsets()));
            return chain.proceed();
        });
        Method insets = container.getDeclaredMethod("onApplyWindowInsets", WindowInsets.class);
        module.hook(insets).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            ViewGroup group = (ViewGroup) chain.getThisObject();
            WindowInsets root = group.getRootWindowInsets();
            int edge = safeEdge(root != null ? root : (WindowInsets) chain.getArg(0));
            Integer previous = safeEdges.put(group, edge);
            if (active(group) && (previous == null || edge != previous)) requestConstraints(group);
            return chain.proceed();
        });

        Class<?> layout = container.getSuperclass();
        Class<?> params = cl.loadClass(layout.getName() + "$LayoutParams");
        Class<?> widget = cl.loadClass("androidx.constraintlayout.core.widgets.ConstraintWidget");
        Method apply = layout.getDeclaredMethod("applyConstraintsFromLayoutParams",
                boolean.class, View.class, widget, params, SparseArray.class);
        Constructor<?> copy = params.getConstructor(ViewGroup.LayoutParams.class);
        Field leftToLeft = params.getField("mResolvedLeftToLeft"), leftToRight = params.getField("mResolvedLeftToRight");
        Field rightToLeft = params.getField("mResolvedRightToLeft"), rightToRight = params.getField("mResolvedRightToRight");
        module.hook(apply).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            if (!container.isInstance(chain.getThisObject())) return chain.proceed();
            ViewGroup group = (ViewGroup) chain.getThisObject();
            int id = ((View) chain.getArg(1)).getId();
            if ((id != idQs && id != idNs) || !active(group) || idGuide == 0
                    || ((SparseArray<?>) chain.getArg(4)).get(idGuide) == null) return chain.proceed();

            // 让约束求解器按最终栏宽测量和摆放通知。系统保留原参数，旋转或关闭分栏后可直接恢复。
            ViewGroup.MarginLayoutParams column = (ViewGroup.MarginLayoutParams) copy.newInstance(chain.getArg(3));
            boolean right = (id == idQs) == clockRight;
            int edge = safeEdges.getOrDefault(group, 0);
            column.width = 0;
            column.leftMargin = right ? 0 : edge;
            column.rightMargin = right ? edge : 0;
            leftToLeft.setInt(column, right ? -1 : 0);
            leftToRight.setInt(column, right ? idGuide : -1);
            rightToLeft.setInt(column, right ? -1 : idGuide);
            rightToRight.setInt(column, right ? 0 : -1);
            Object[] args = chain.getArgs().toArray();
            args[3] = column;
            return chain.proceed(args);
        });
    }

    private static int safeEdge(WindowInsets insets) {
        DisplayCutout cutout = insets == null ? null : insets.getDisplayCutout();
        return cutout == null ? 0 : Math.max(cutout.getSafeInsetLeft(), cutout.getSafeInsetRight());
    }

    private void requestConstraints(ViewGroup group) {
        // ConstraintLayout 只在子视图请求布局时重建约束。
        View qs = directChild(group, idQs);
        if (qs != null) qs.requestLayout();
    }

    private static View directChild(ViewGroup group, int id) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getId() == id) return child;
        }
        return null;
    }

    /** 清除全部按钮：时间正下方，水平居中。 */
    private void placeClear(ViewGroup p) {
        if (p.getWidth() <= p.getHeight()) return;
        View clear = directChild(p, idClear);
        if (clear == null || clear.getVisibility() == View.GONE) return;
        View container = directChild(p, idContainer);
        View qs = container instanceof ViewGroup group ? directChild(group, idQs) : null;
        View clock = qs == null ? null : qs.findViewById(ID_CLOCK);
        if (clock == null || clock.getWidth() == 0) return;
        int[] o = offsetIn(clock, p);
        if (o == null) return;
        int w = clear.getMeasuredWidth() > 0 ? clear.getMeasuredWidth() : clear.getWidth();
        int h = clear.getMeasuredHeight() > 0 ? clear.getMeasuredHeight() : clear.getHeight();
        int l = o[0] + clock.getWidth() / 2 - w / 2;
        Integer vb;
        synchronized (NcHeader.VISUAL_BOTTOM) {
            vb = NcHeader.VISUAL_BOTTOM.get(clock);
        }
        int t = o[1] + (vb == null ? clock.getHeight() : vb) + Math.round(12 * p.getResources().getDisplayMetrics().density);
        clear.layout(l, t, l + w, t + h);
    }

    /** v 在祖先 anc 中的布局位置（不含动画位移）。 */
    static int[] offsetIn(View v, View anc) {
        int x = 0, y = 0;
        View c = v;
        while (c != null && c != anc) {
            x += c.getLeft();
            y += c.getTop();
            Object pp = c.getParent();
            c = pp instanceof View ? (View) pp : null;
        }
        return c == anc ? new int[]{x, y} : null;
    }

    /** 通知不再排在时间日期下方：从状态栏下方开始。 */
    private int topPadding(View v) {
        if (idStatusBarHeight == 0) {
            idStatusBarHeight = v.getResources().getIdentifier("status_bar_height", "dimen", "android");
        }
        int sb = idStatusBarHeight == 0 ? 0 : v.getResources().getDimensionPixelSize(idStatusBarHeight);
        return sb + Math.round(8 * v.getResources().getDisplayMetrics().density);
    }

    private void load() {
        on = !"0".equals(Conf.get("persist.land.nc_land_split", "1").trim());
        clockRight = "right".equals(Conf.get("persist.land.nc_land_side", "left").trim());
    }
}
