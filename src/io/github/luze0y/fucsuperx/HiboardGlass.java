package io.github.luze0y.fucsuperx;

import android.content.pm.ApplicationInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/** 负一屏背景模糊：Launcher 侧滑动过渡模糊 + com.vivo.hiboard 侧背景模糊层。 */
final class HiboardGlass {
    static final String PROP_BLUR = "persist.land.hiboard_blur_percent";
    static final String DEFAULT_BLUR = "100";
    private static final String TAG = "FucSuperX";
    private static final ThreadLocal<Boolean> IN_PROGRESS = ThreadLocal.withInitial(() -> false);
    private static final ThreadLocal<Boolean> REPLAYING = ThreadLocal.withInitial(() -> false);
    private static final Map<View, Request> SCENE_REQUESTS = new WeakHashMap<>();
    private static final Map<View, Request> SURFACE_REQUESTS = new WeakHashMap<>();
    private static final Map<Integer, Boolean> RESOURCE_NAMES = new ConcurrentHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable REAPPLY = HiboardGlass::reapply;
    private static volatile int percent = 100;
    private static volatile boolean sceneInstalled;
    private static volatile boolean surfaceInstalled;

    private static final class Request {
        Method setter;
        float value;
        float second;
        boolean clarity;

        void set(Method setter, float value, float second, boolean clarity) {
            this.setter = setter;
            this.value = value;
            this.second = second;
            this.clarity = clarity;
        }
    }

    private HiboardGlass() {
    }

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

    private static Request remember(Map<View, Request> map, View view, Method setter,
                                    float value, float second, boolean clarity) {
        synchronized (map) {
            Request r = map.get(view);
            if (r == null) {
                r = new Request();
                map.put(view, r);
            }
            r.set(setter, value, second, clarity);
            return r;
        }
    }

    /** 仅 launcher 主进程：Hook 负一屏滑动进度回调与 TransitionBlurView.setClarity。 */
    static void installLauncher(XposedModule module, ClassLoader loader, ApplicationInfo ai) throws Throwable {
        if (sceneInstalled) return;
        percent = readPercent();
        LauncherDex.Targets targets = LauncherDex.get(module, loader, ai);
        Method progress = targets.hiboardProgress;
        Method clarity = targets.hiboardClarity;
        if (progress == null || clarity == null
                || progress.getReturnType() != void.class
                || clarity.getReturnType() != void.class
                || !View.class.isAssignableFrom(clarity.getDeclaringClass())) {
            throw new NoSuchMethodException("HiBoard transition blur ABI mismatch");
        }
        progress.setAccessible(true);
        clarity.setAccessible(true);
        final Method clarityMethod = clarity;
        module.hook(progress).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            boolean previous = IN_PROGRESS.get();
            IN_PROGRESS.set(true);
            try {
                return chain.proceed();
            } finally {
                IN_PROGRESS.set(previous);
            }
        });
        module.hook(clarityMethod).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            View view = (View) chain.getThisObject();
            float nativeValue = ((Number) chain.getArg(0)).floatValue();
            float dim = ((Number) chain.getArg(1)).floatValue();
            if (REPLAYING.get() || !IN_PROGRESS.get() || !Float.isFinite(nativeValue)) return chain.proceed();
            remember(SCENE_REQUESTS, view, clarityMethod, nativeValue, dim, true);
            float adjusted = scaleClarity(nativeValue);
            if (adjusted == nativeValue) return chain.proceed();
            return chain.proceed(new Object[]{adjusted, dim});
        });
        subscribe();
        sceneInstalled = true;
        Log.i(TAG, "HiBoard scene blur hook installed; clarity=" + clarityMethod);
    }

    /** 仅 com.vivo.hiboard 主进程：Hook 资源名 hiboard_blur_view 的 setMaterialBlurRadius(float)。 */
    static void installHiboard(XposedModule module) throws Throwable {
        if (surfaceInstalled) return;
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
            return;
        }
        material.setAccessible(true);
        final Method setter = material;
        module.hook(setter).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            if (REPLAYING.get()) return chain.proceed();
            Object arg = chain.getArg(0);
            if (!(arg instanceof Float) || !Float.isFinite((Float) arg)) return chain.proceed();
            View view = (View) chain.getThisObject();
            if (!isHiBoardBlurView(view)) return chain.proceed();
            float nativeValue = (Float) arg;
            remember(SURFACE_REQUESTS, view, setter, nativeValue, 0f, false);
            float adjusted = scaleRadius(nativeValue);
            if (adjusted == nativeValue) return chain.proceed();
            return chain.proceed(new Object[]{adjusted});
        });
        subscribe();
        surfaceInstalled = true;
        Log.i(TAG, "HiBoard surface blur hook installed");
    }

    private static boolean isHiBoardBlurView(View view) {
        int id = view.getId();
        if (id == View.NO_ID) return false;
        Boolean hit = RESOURCE_NAMES.get(id);
        if (hit == null) {
            boolean yes = false;
            try {
                yes = "hiboard_blur_view".equals(view.getResources().getResourceEntryName(id));
            } catch (Throwable ignored) {
            }
            hit = yes;
            RESOURCE_NAMES.put(id, hit);
        }
        return hit;
    }

    private static void subscribe() {
        Conf.subscribe(key -> {
            if (!Conf.key(PROP_BLUR).equals(key) && !"sysglass_tint".equals(key)) return;
            // 合并连续拖动滑块产生的多次通知，避免重复遍历/重放。
            MAIN.removeCallbacks(REAPPLY);
            MAIN.postDelayed(REAPPLY, 80);
        });
    }

    private static void reapply() {
        percent = readPercent();
        REPLAYING.set(true);
        int count = 0;
        try {
            synchronized (SCENE_REQUESTS) {
                for (Map.Entry<View, Request> entry : SCENE_REQUESTS.entrySet()) {
                    View view = entry.getKey();
                    Request r = entry.getValue();
                    if (view == null || r == null || r.setter == null || !view.isAttachedToWindow()) continue;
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
                    if (view == null || r == null || r.setter == null || !view.isAttachedToWindow()) continue;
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
