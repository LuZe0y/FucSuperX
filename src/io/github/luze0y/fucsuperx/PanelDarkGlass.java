package io.github.luze0y.fucsuperx;

import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewParent;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/** 通知中心和控制中心的玻璃各自叠加深色染色。 */
final class PanelDarkGlass {
    static final String NOTIFICATION_KEY = "persist.land.nc_dark_glass";
    static final String CONTROL_KEY = "persist.land.cc_dark_glass";
    static final String DEPTH_KEY = "persist.land.panel_dark_glass_depth";
    static final String DEFAULT_DEPTH = "50";
    private static final String TAG = "FucSuperX";
    private static final int NOTIFICATIONS = 1, CONTROL_CENTER = 2;
    private static final int SOURCE_OVER = 0;

    private record Options(int enabled, float opacity) {
        static Options read() {
            int nc = "1".equals(Conf.get(NOTIFICATION_KEY, "0").trim()) ? NOTIFICATIONS : 0;
            int cc = "1".equals(Conf.get(CONTROL_KEY, "0").trim()) ? CONTROL_CENTER : 0;
            int depth;
            try {
                depth = Integer.parseInt(Conf.get(DEPTH_KEY, DEFAULT_DEPTH).trim());
            } catch (NumberFormatException e) {
                depth = Integer.parseInt(DEFAULT_DEPTH);
            }
            return new Options(nc | cc, Math.max(0, Math.min(100, depth)) / 100f);
        }
    }

    private record Mask(Field color, Field opacity, Field blend) {
        Mask(Class<?> geometry, int slot) throws NoSuchFieldException {
            this(geometry.getField("mMaskColor_" + slot), geometry.getField("mMaskOpacity_" + slot),
                    geometry.getField("mMaskFusion_" + slot));
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable reloadTask = this::reload;
    private final Class<?> notificationPanel;
    private final Method viewRoot, renderer, entries, applyGeometry;
    private final Field geometries, glass;
    private final Mask usualMask, extraMask;
    private volatile WeakReference<View> holder = new WeakReference<>(null);
    private volatile boolean unlocked = true;
    private volatile Options options = Options.read();

    PanelDarkGlass(XposedModule module, Method viewRoot, Class<?> notificationPanel)
            throws ReflectiveOperationException {
        this.viewRoot = viewRoot;
        this.notificationPanel = notificationPanel;
        renderer = viewRoot.getReturnType().getMethod("getVivoBlurRender");
        Class<?> renderType = Class.forName("android.view.blur.VivoBlurRender");
        Class<?> geometry = View.class.getMethod("getBlurGeometry", int.class).getReturnType();
        applyGeometry = renderType.getMethod("setBlurGeometryToRenderNode", View.class, geometry, boolean.class);
        geometries = renderType.getDeclaredField("mBlurViewGeometries");
        geometries.setAccessible(true);
        entries = geometries.getType().getMethod("entrySet");
        entries.setAccessible(true);
        glass = geometry.getField("mNeedGlassEffect");
        usualMask = new Mask(geometry, 3);
        extraMask = new Mask(geometry, 7);

        module.hook(applyGeometry).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Options current = options;
            if (!unlocked || current.enabled() == 0 || current.opacity() == 0f) return chain.proceed();
            View view = (View) chain.getArg(0);
            Object params = chain.getArg(1);
            if (params == null || !glass.getBoolean(params)
                    || (current.enabled() & panelOf(view, holder.get())) == 0) return chain.proceed();

            // 主线程和动画线程共用几何数据，提交材质后恢复厂商的染色参数。
            synchronized (params) {
                Mask mask = usualMask.opacity().getFloat(params) == 0f ? usualMask : extraMask;
                if (mask.opacity().getFloat(params) != 0f) return chain.proceed();
                int color = mask.color().getInt(params);
                int blend = mask.blend().getInt(params);
                try {
                    mask.color().setInt(params, Color.BLACK);
                    mask.opacity().setFloat(params, current.opacity());
                    mask.blend().setInt(params, SOURCE_OVER);
                    return chain.proceed();
                } finally {
                    mask.color().setInt(params, color);
                    mask.opacity().setFloat(params, 0f);
                    mask.blend().setInt(params, blend);
                }
            }
        });

        Conf.subscribe(key -> {
            if (Conf.key(NOTIFICATION_KEY).equals(key) || Conf.key(CONTROL_KEY).equals(key)
                    || Conf.key(DEPTH_KEY).equals(key)) {
                main.removeCallbacks(reloadTask);
                main.post(reloadTask);
            }
        });
    }

    void attach(View view) {
        holder = new WeakReference<>(view);
        int panels = options.enabled();
        if (panels != 0) main.post(() -> refresh(panels));
    }

    void setUnlocked(boolean value) {
        if (unlocked == value) return;
        unlocked = value;
        int panels = options.enabled();
        if (panels != 0) main.post(() -> refresh(panels));
    }

    private void reload() {
        Options previous = options;
        Options next = Options.read();
        options = next;
        int changed = previous.enabled() ^ next.enabled();
        if (previous.opacity() != next.opacity()) changed |= next.enabled();
        if (unlocked && changed != 0) refresh(changed);
    }

    private int panelOf(View view, View root) {
        if (root == null) return 0;
        for (View child = view; child != null;) {
            ViewParent parent = child.getParent();
            if (parent == root) {
                if (notificationPanel.isInstance(child)) return NOTIFICATIONS;
                return NcBackground.isControlCenter(child) ? CONTROL_CENTER : 0;
            }
            child = parent instanceof View ancestor ? ancestor : null;
        }
        return 0;
    }

    private void refresh(int panels) {
        View root = holder.get();
        if (root == null || panels == 0) return;
        try {
            Object vr = viewRoot.invoke(root);
            if (vr == null) return;
            Object blur = renderer.invoke(vr);
            if (blur == null) return;
            Object map = geometries.get(blur);
            if (map == null) return;
            Iterable<?> current = (Iterable<?>) entries.invoke(map);
            if (current == null) return;
            List<View> views = new ArrayList<>();
            List<Object> paramsList = new ArrayList<>();
            for (Object item : current) {
                Map.Entry<?, ?> entry = (Map.Entry<?, ?>) item;
                View view = entry.getKey() instanceof View v ? v : null;
                Object params = entry.getValue();
                if (view != null && params != null && glass.getBoolean(params)
                        && (panels & panelOf(view, root)) != 0) {
                    views.add(view);
                    paramsList.add(params);
                }
            }
            for (int i = 0; i < views.size(); i++) {
                View view = views.get(i);
                applyGeometry.invoke(null, view, paramsList.get(i), false);
                view.invalidate();
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "panel dark glass refresh failed", e);
        }
    }
}
