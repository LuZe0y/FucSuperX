package io.github.luze0y.fucsuperx;

import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.pm.ApplicationInfo;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/** 桌面小组件背景板透明度：只缩放宿主 View 背景 Drawable，不处理前景或组件内容。 */
final class LauncherWidget {
    static final String PROP_ON = "persist.land.widget_on";
    private static final String PROP_ALPHA = "persist.land.widget_alpha";
    private static final String TAG = "FucSuperX";
    private static final String[] RIPPLE_ALPHA_WIDGETS = {
            "com.vivo.healthwidget/com.vivo.healthwidget.sleep.SleepWidget",
            "com.vivo.devicepower/com.vivo.devicepower.widget.WhiteDevicePowerWidget",
            "com.vivo.devicepower/com.vivo.devicepower.widget.DarkDevicePowerWidget",
    };

    private final XposedModule module;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WeakHashMap<View, Plate> plates = new WeakHashMap<>();
    private final ArrayList<Class<?>> hosts = new ArrayList<>();
    private final WeakHashMap<Class<?>, Method> infoMethods = new WeakHashMap<>();
    private float multiplier = 1f;

    private static final class Plate {
        final WeakReference<Drawable> drawable;
        int original, applied;

        Plate(Drawable d) {
            drawable = new WeakReference<>(d);
            original = applied = d.getAlpha();
        }
    }

    private final Runnable refresh = () -> {
        load();
        for (View v : new ArrayList<>(plates.keySet())) {
            if (v != null && v.isAttachedToWindow()) update(v);
        }
    };

    LauncherWidget(XposedModule module) {
        this.module = module;
    }

    private void load() {
        multiplier = 1f;
        if ("0".equals(Conf.get(PROP_ON, "0").trim())) return;
        multiplier = SbGlyph.number(Conf.get(PROP_ALPHA, "1"), 1f, 0f, 1f);
    }

    void install(ClassLoader cl, ApplicationInfo ai) {
        LauncherDex.Targets targets = LauncherDex.get(module, cl, ai);
        hosts.clear();
        hosts.addAll(targets.widgetHosts);
        load();
        // The background may have been inflated or set before the view had a parent.
        hook("onAttachedToWindow");
        hook("onDetachedFromWindow");
        hook("setBackgroundDrawable", Drawable.class);
        hook("setBackground", Drawable.class);
        // setBackgroundColor can reuse an existing ColorDrawable without replacing it.
        hook("setBackgroundColor", int.class);
        Conf.subscribe(key -> {
            if (Conf.key(PROP_ON).equals(key) || Conf.key(PROP_ALPHA).equals(key)) {
                main.removeCallbacks(refresh);
                main.post(refresh);
            }
        });
        new LauncherWidgetText(module, targets.textHosts).install();    }

    private void hook(String name, Class<?>... args) {
        try {
            Method method = View.class.getDeclaredMethod(name, args);
            module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                View v = (View) chain.getThisObject();
                if (Looper.myLooper() != Looper.getMainLooper()) return chain.proceed();
                if ("onDetachedFromWindow".equals(name)) {
                    restore(plates.remove(v));
                    return chain.proceed();
                }
                if ("setBackgroundColor".equals(name) && v.getBackground() instanceof ColorDrawable) {
                    // Restore before the system changes the color, so the new alpha is unscaled.
                    restore(plates.remove(v));
                }
                Object result = chain.proceed();
                if (v.isAttachedToWindow() || "onAttachedToWindow".equals(name)) update(v);
                return result;
            });
        } catch (Throwable t) {
            Log.w(TAG, "widget plate: hook unavailable: " + name, t);
        }
    }

    private boolean insideWidget(View v) {
        for (View p = v; p != null; p = p.getParent() instanceof View parent ? parent : null) {
            if (p instanceof AppWidgetHostView) return true;
            for (Class<?> host : hosts) if (host.isInstance(p)) return true;
        }
        return false;
    }

    private AppWidgetProviderInfo providerInfo(View p) {
        if (p instanceof AppWidgetHostView host) return host.getAppWidgetInfo();
        if (!isHost(p)) return null;
        Method m = infoMethods.get(p.getClass());
        if (m == null) {
            m = findAppWidgetInfo(p.getClass());
            if (m != null) infoMethods.put(p.getClass(), m);
        }
        if (m == null) return null;
        try {
            Object value = m.invoke(p);
            return value instanceof AppWidgetProviderInfo info ? info : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean isHost(View p) {
        if (p instanceof AppWidgetHostView) return true;
        for (Class<?> host : hosts) if (host.isInstance(p)) return true;
        return false;
    }

    private static Method findAppWidgetInfo(Class<?> c) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod("getAppWidgetInfo");
                if (m.getParameterCount() == 0) {
                    m.setAccessible(true);
                    return m;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private boolean adjustRippleAlpha(View v) {
        for (View p = v; p != null; p = p.getParent() instanceof View parent ? parent : null) {
            if (!isHost(p)) continue;
            AppWidgetProviderInfo info = providerInfo(p);
            ComponentName provider = info == null ? null : info.provider;
            if (provider == null) continue;
            String component = provider.flattenToString();
            for (String target : RIPPLE_ALPHA_WIDGETS) if (target.equals(component)) return true;
            return false;
        }
        return false;
    }

    private void update(View v) {
        Plate plate = plates.get(v);
        Drawable current = v.getBackground();
        if (plate != null && plate.drawable.get() != current) {
            restore(plate);
            plates.remove(v);
            plate = null;
        }
        if (current == null || v instanceof TextView) return;
        if (current instanceof RippleDrawable && !adjustRippleAlpha(v)) return;
        if (plate == null) {
            if (!insideWidget(v)) return;
            plate = new Plate(current);
            plates.put(v, plate);
        }
        int alpha = current.getAlpha();
        if (alpha != plate.applied) plate.original = alpha;
        int next = Math.round(plate.original * multiplier);
        if (next != alpha && current.mutate() == current) {
            current.setAlpha(next);
            v.invalidate();
        }
        plate.applied = current.getAlpha();
    }

    private static void restore(Plate plate) {
        if (plate == null || plate.original == plate.applied) return;
        Drawable d = plate.drawable.get();
        if (d != null && d.getAlpha() == plate.applied) d.setAlpha(plate.original);
    }
}
