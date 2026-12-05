package io.github.luze0y.fucsuperx;

import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/** 改通知列表的顶部留白，日期和时钟维持原来的测量高度和位置。 */
final class NcSpacing {
    private static final String TAG = "FucSuperX";
    private static final String SHADE = "com.android.systemui.shade.";
    private final XposedModule module;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WeakReference<Object> panel = new WeakReference<>(null);
    private volatile float gapDp;

    NcSpacing(XposedModule module) {
        this.module = module;
    }

    void install(ClassLoader cl) throws ReflectiveOperationException {
        Class<?> qs = cl.loadClass(SHADE + "QuickSettingsControllerImpl");
        Field state = qs.getDeclaredField("mBarState");
        Field view = qs.getDeclaredField("mPanelView");
        state.setAccessible(true);
        view.setAccessible(true);
        Method padding = qs.getDeclaredMethod("calculateNotificationsTopPadding", float.class, int.class, boolean.class);
        Method refresh = cl.loadClass(SHADE + "NotificationPanelViewController")
                .getDeclaredMethod("requestScrollerTopPaddingUpdate");
        refresh.setAccessible(true);
        load();
        module.hook(refresh).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object self = chain.getThisObject();
            if (panel.get() != self) panel = new WeakReference<>(self);
            return chain.proceed();
        });
        module.hook(padding).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            Object self = chain.getThisObject();
            if (gapDp == 0f || !(result instanceof Float base) || state.getInt(self) != 0
                    || !(view.get(self) instanceof View v)
                    || v.getResources().getConfiguration().orientation != Configuration.ORIENTATION_PORTRAIT) return result;
            float density = v.getResources().getDisplayMetrics().density;
            return Math.max(0f, base + Math.round(gapDp * density));
        });
        Conf.subscribe(key -> {
            if (key == null || !key.startsWith("nc_")) return;
            main.post(() -> {
                float previous = gapDp;
                load();
                Object current = panel.get();
                if (gapDp == previous || current == null) return;
                try {
                    refresh.invoke(current);
                } catch (ReflectiveOperationException e) {
                    Log.w(TAG, "nc spacing refresh failed", e);
                }
            });
        });
    }

    private void load() {
        gapDp = "0".equals(Conf.get("persist.land.nc_bigclock", "1").trim()) ? 0f
                : SbGlyph.number(Conf.get("persist.land.nc_notify_gap", "0"), 0f, -24f, 120f);
    }
}
