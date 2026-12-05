package io.github.luze0y.fucsuperx;

import android.view.Display;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

final class PanelBlurFps {
    static final String KEY = "persist.land.sysglass_panel_fps";
    static final String SYSTEM = "system", BACKGROUND = "background", DISPLAY = "display";

    static void install(XposedModule module, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> shade = loader.loadClass("com.android.systemui.shade.NotificationShadeWindowView");
        Class<?> render = loader.loadClass("android.view.blur.VivoBlurRender");
        Field root = render.getDeclaredField("mBlurRootView");
        Field tracker = render.getDeclaredField("mFrameRateTracker");
        root.setAccessible(true);
        tracker.setAccessible(true);
        Method level = render.getDeclaredMethod("setGlobalRecordingFrameRateLevel", int.class);
        Method target = tracker.getType().getDeclaredMethod("calculateTargetFrameRate");
        Method reset = tracker.getType().getMethod("reset", int.class);
        reset.setAccessible(true);
        Map<Object, Integer> fixed = Collections.synchronizedMap(new WeakHashMap<>());

        module.deoptimize(render.getDeclaredMethod("checkFrameRateUpdateInLevelMode"));
        module.hook(target).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Integer fps = fixed.get(chain.getThisObject());
            return fps == null ? chain.proceed() : fps;
        });
        module.hook(level).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object renderer = chain.getThisObject();
            View view = (View) root.get(renderer);
            if (!shade.isInstance(view)) return chain.proceed();
            Object frameTracker = tracker.get(renderer);
            if (frameTracker != null) fixed.remove(frameTracker);
            // 两个面板完全展开时才请求 level 3，收起、锁屏等其他级别走系统策略。
            if ((int) chain.getArg(0) != 3) return chain.proceed();
            String mode = Conf.get(KEY, SYSTEM).trim();
            if (BACKGROUND.equals(mode)) {
                // 原生 level 0 解除后台 VSync 限速，LayerRecorder 按背景图层提交的新帧更新。
                return chain.proceed(new Object[]{0});
            }
            Display display = view.getDisplay();
            Display.Mode displayMode = display == null ? null : display.getMode();
            if (DISPLAY.equals(mode) && displayMode != null) {
                int fps = Math.round(displayMode.getRefreshRate());
                // 240 是框架的不限帧值。其余档位只在目标小于当前上限时才会生效。
                if (fps >= 240) return chain.proceed(new Object[]{0});
                if (fps > 0 && frameTracker != null) {
                    reset.invoke(frameTracker, 240);
                    fixed.put(frameTracker, fps);
                }
            }
            return chain.proceed();
        });
    }
}
