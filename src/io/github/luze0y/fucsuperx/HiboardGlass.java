package io.github.luze0y.fucsuperx;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/** HiBoard background blur in Launcher plus the native blur layer in com.vivo.hiboard. */
final class HiboardGlass {
    static final String PROP_BLUR = "persist.land.hiboard_blur_percent";
    static final String DEFAULT_BLUR = "100";
    private static final String TAG = "FucSuperX";
    private static final ThreadLocal<Boolean> IN_PROGRESS = ThreadLocal.withInitial(() -> false);
    private static final ThreadLocal<Boolean> REPLAYING = ThreadLocal.withInitial(() -> false);
    private static final Map<View, Request> SCENE_REQUESTS = new WeakHashMap<>();
    private static final Map<View, Request> SURFACE_REQUESTS = new WeakHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile int percent = 100;
    private static volatile boolean sceneInstalled;
    private static volatile boolean surfaceInstalled;

    private static final class Request {
        final Method setter;
        final float value;
        final float second;
        final boolean clarity;

        Request(Method setter, float value, float second, boolean clarity) {
            this.setter = setter;
            this.value = value;
            this.second = second;
            this.clarity = clarity;
        }
    }

    private HiboardGlass() {}

    private static int readPercent() {
        try {
            return Math.max(0, Math.min(100,
                    Integer.parseInt(Conf.get(PROP_BLUR, DEFAULT_BLUR).trim())));
        } catch (Throwable ignored) {
            return 100;
        }
    }

    private static float scaleClarity(float nativeValue) {
        return 1f - (1f - nativeValue) * percent / 100f;
    }

    private static float scaleRadius(float nativeValue) {
        return nativeValue * percent / 100f;
    }

    static void installLauncher(XposedModule module, ClassLoader loader) throws Throwable {
        if (sceneInstalled) return;
        sceneInstalled = true;
        percent = readPercent();
        Class<?> controller = loader.loadClass("com.android.quickstep.hiboard.HiBoardBlurControllerImpl");
        Method progress = controller.getDeclaredMethod("onHiBoardProgressed", float.class);
        Class<?> blurView = loader.loadClass("com.android.quickstep.views.TransitionBlurView");
        Method clarity = blurView.getDeclaredMethod("setClarity", float.class, float.class);
        if (progress.getReturnType() != void.class || clarity.getReturnType() != void.class
                || !View.class.isAssignableFrom(blurView)) {
            throw new NoSuchMethodException("HiBoard transition blur ABI mismatch");
        }
        progress.setAccessible(true);
        clarity.setAccessible(true);
        module.hook(progress).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            boolean previous = IN_PROGRESS.get();
            IN_PROGRESS.set(true);
            try { return chain.proceed(); }
            finally { IN_PROGRESS.set(previous); }
        });
        module.hook(clarity).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            View view = (View) chain.getThisObject();
            float nativeValue = ((Number) chain.getArg(0)).floatValue();
            float dim = ((Number) chain.getArg(1)).floatValue();
            if (REPLAYING.get() || !IN_PROGRESS.get() || !Float.isFinite(nativeValue)) return chain.proceed();
            synchronized (SCENE_REQUESTS) {
                SCENE_REQUESTS.put(view, new Request(clarity, nativeValue, dim, true));
            }
            float adjusted = scaleClarity(nativeValue);
            if (adjusted == nativeValue) return chain.proceed();
            return chain.proceed(new Object[]{adjusted, dim});
        });
        subscribe(module);
        Log.i(TAG, "HiBoard scene blur hook installed; clarity=" + clarity);
    }

    static void installHiboard(XposedModule module) throws Throwable {
        if (surfaceInstalled) return;
        surfaceInstalled = true;
        percent = readPercent();
        Method material = null;
        for (Method method : View.class.getDeclaredMethods()) {
            if ("setMaterialBlurRadius".equals(method.getName())
                    && method.getParameterTypes().length == 1
                    && method.getParameterTypes()[0] == float.class
                    && method.getReturnType() == void.class) {
                material = method;
                break;
            }
        }
        if (material == null) {
            Log.i(TAG, "HiBoard surface blur hook unavailable: View.setMaterialBlurRadius(float)");
            subscribe(module);
            return;
        }
        material.setAccessible(true);
        Method setter = material;
        module.hook(setter).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            View view = (View) chain.getThisObject();
            if (REPLAYING.get() || !isHiBoardBlurView(view)) return chain.proceed();
            Object arg = chain.getArg(0);
            if (!(arg instanceof Float) || !Float.isFinite((Float) arg)) return chain.proceed();
            float nativeValue = (Float) arg;
            synchronized (SURFACE_REQUESTS) {
                SURFACE_REQUESTS.put(view, new Request(setter, nativeValue, 0f, false));
            }
            float adjusted = scaleRadius(nativeValue);
            if (adjusted == nativeValue) return chain.proceed();
            return chain.proceed(new Object[]{adjusted});
        });
        subscribe(module);
        Log.i(TAG, "HiBoard surface blur hook installed");
    }

    private static boolean isHiBoardBlurView(View view) {
        if (view.getId() == View.NO_ID) return false;
        try {
            return "hiboard_blur_view".equals(view.getResources().getResourceEntryName(view.getId()));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void subscribe(XposedModule module) {
        Conf.subscribe(key -> {
            if (!Conf.key(PROP_BLUR).equals(key) && !"sysglass_tint".equals(key)) return;
            MAIN.post(() -> reapply(module));
        });
    }

    private static void reapply(XposedModule module) {
        percent = readPercent();
        REPLAYING.set(true);
        int count = 0;
        try {
            synchronized (SCENE_REQUESTS) {
                for (Map.Entry<View, Request> entry : SCENE_REQUESTS.entrySet()) {
                    View view = entry.getKey();
                    Request r = entry.getValue();
                    if (view == null || !view.isAttachedToWindow()) continue;
                    try {
                        r.setter.invoke(view, scaleClarity(r.value), r.second);
                        view.invalidate();
                        count++;
                    } catch (Throwable error) {
                        Log.w(TAG, "HiBoard scene blur replay failed", error);
                    }
                }
            }
            synchronized (SURFACE_REQUESTS) {
                for (Map.Entry<View, Request> entry : SURFACE_REQUESTS.entrySet()) {
                    View view = entry.getKey();
                    Request r = entry.getValue();
                    if (view == null || !view.isAttachedToWindow()) continue;
                    try {
                        r.setter.invoke(view, scaleRadius(r.value));
                        view.invalidate();
                        count++;
                    } catch (Throwable error) {
                        Log.w(TAG, "HiBoard surface blur replay failed", error);
                    }
                }
            }
        } finally {
            REPLAYING.set(false);
        }
        Log.i(TAG, "HiBoard blur updated percent=" + percent + " views=" + count);
    }
}
