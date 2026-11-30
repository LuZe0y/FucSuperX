package io.luze0y.islandglass;

import android.graphics.Bitmap;
import android.graphics.RenderNode;
import android.hardware.HardwareBuffer;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedInterface.HookHandle;
import io.github.libxposed.api.XposedModule;

/** 把通知中心的静态背景直接交给原生玻璃合成器。 */
final class NcGlassBackdrop {
    private record Input(Object owner, Object renderer, Object callback, Bitmap bitmap, long texture) {}

    private final XposedModule module;
    private final Method renderer;
    private final Field commit;
    private final Field blurRoot;
    private final Method background;
    private HookHandle commitHook;
    private volatile Input input;
    private long texture = Long.MIN_VALUE;

    NcGlassBackdrop(XposedModule module, Class<?> root) throws ReflectiveOperationException {
        this.module = module;
        renderer = root.getMethod("getVivoBlurRender");
        Class<?> render = Class.forName("android.view.blur.VivoBlurRender");
        commit = render.getDeclaredField("mCommitBlurContext");
        blurRoot = render.getDeclaredField("mBlurManagerId");
        commit.setAccessible(true);
        blurRoot.setAccessible(true);
        background = RenderNode.class.getMethod("setBackgroundBuffer", long.class, long.class,
                int.class, HardwareBuffer.class, int.class, float.class, boolean.class, Bitmap.class, boolean.class);
    }

    void set(Object owner, Object root, Bitmap bitmap) throws ReflectiveOperationException {
        Object render = renderer.invoke(root);
        if (render == null) return;
        Object callback = commit.get(render);
        if (commitHook == null) {
            Method onCommit = callback.getClass().getMethod("onBlurCommit", long.class);
            commitHook = module.hook(onCommit).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                Input current = input;
                if (current == null || chain.getThisObject() != current.callback()) return result;
                long ptr = (long) chain.getArg(0);
                if (ptr != 0 && ptr == blurRoot.getLong(current.renderer())) {
                    // 走原生的位图输入路径，保留材质分组、折射和高光。
                    background.invoke(null, ptr, current.texture(), 0, null, 0, 1f, false, current.bitmap(), false);
                }
                return result;
            });
        }
        input = new Input(owner, render, callback, bitmap, ++texture);
    }

    void clear(Object owner) {
        if (input != null && input.owner() == owner) input = null;
    }

    void stop() {
        input = null;
        if (commitHook != null) {
            commitHook.unhook();
            commitHook = null;
        }
    }
}
