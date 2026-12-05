package io.github.luze0y.fucsuperx;

import android.content.res.Configuration;
import android.graphics.RuntimeShader;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewParent;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/** 在通知中心的文字笔画内渲染通知卡的玻璃预设。 */
final class NcTextGlass {
    private static final String TAG = "FucSuperX";
    private static final ThreadLocal<Float> APPLYING_BLUR = new ThreadLocal<>();
    private static final int CONTENT_TYPE = 2;
    private static final int GLYPH_EFFECT = 4;
    private static final long WAIT_TIMEOUT_NS = 120_000_000L;
    private static final long REVEAL_DURATION_NS = 90_000_000L;

    record Options(boolean enabled, float tint, float blur, float saturation, float opacity,
                   float refraction, float refractionRange, float light, float lightWidth) {
        static Options read() {
            return new Options("1".equals(Conf.get("nc_text_glass", "0").trim()),
                    factor("tint", 3f), factor("blur", 3f), factor("sat", 3f), factor("alpha", 1f),
                    factor("refr", 3f), factor("refr_r", 3f), factor("light", 3f), factor("light_w", 3f));
        }

        private static float factor(String key, float max) {
            try {
                float value = Float.parseFloat(Conf.get("nc_text_glass_" + key, "1").trim());
                return Float.isNaN(value) ? 1f : Math.max(0f, Math.min(max, value));
            } catch (NumberFormatException e) {
                return 1f;
            }
        }
    }

    private record Material(int style, boolean night) {}
    private record Applied(Material material, Options options,
                           NcTextGlassShader.Preset preset, RuntimeShader shader) {}
    private record Api(Method style, Method dynamicColors, Method setMaterial, Method setFallback,
                       Method setVibrancy, Method clearMaterial) {}
    private record BackdropApi(Method viewRoot, Method blurRender, Field state,
                               Field layerDirtyOnce, Field frameDrawnWithBackground,
                               Method onStart, Method onStop) {}

    private final XposedModule module;
    private final ClassLoader systemUiLoader;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final NcTextGlassShader shaderSource = new NcTextGlassShader();
    private final Map<TextView, Applied> applied = new WeakHashMap<>();
    private final View.OnAttachStateChangeListener detach = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View view) {}
        @Override public void onViewDetachedFromWindow(View view) {
            clear((TextView) view);
        }
    };
    private final Choreographer.FrameCallback revealTick = this::onRevealFrame;
    private volatile Options options;
    private boolean unavailable;
    private Api api;
    private BackdropApi backdropApi;
    private boolean backdropApiChecked;
    private boolean lifecycleHooked;
    private volatile WeakReference<Object> trackedRender = new WeakReference<>(null);
    private float headerAlpha = 1f;
    private float backdropAlpha = 1f;
    private float appliedRevealAlpha = 1f;
    private boolean appliedRevealFallback = true;
    private boolean revealFallback = true;
    private boolean waitingBackdrop;
    private boolean revealing;
    private long waitStartNs;
    private long revealStartNs;
    private boolean framePosted;

    NcTextGlass(XposedModule module, ClassLoader systemUiLoader) {
        this.module = module;
        this.systemUiLoader = systemUiLoader;
    }

    static Float applyingBlur() {
        return APPLYING_BLUR.get();
    }

    boolean enabled() {
        return options != null && options.enabled();
    }

    boolean hasGlass(View view) {
        return enabled() && applied.containsKey(view);
    }

    void load() {
        options = Options.read();
    }

    void apply(TextView clock, TextView date) {
        if (!enabled() || unavailable) {
            clear(clock);
            clear(date);
            return;
        }
        try {
            if (clock == null || !clock.isAttachedToWindow()) return;
            resolve();
            int style = (Integer) api.style().invoke(null, clock, 1, false);
            if (style <= 0) {
                clear(clock);
                clear(date);
                return;
            }
            boolean night = (clock.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            Material material = new Material(style, night);
            boolean first = applied.isEmpty();
            apply(clock, material);
            apply(date, material);
            if (first && !applied.isEmpty()) {
                Object render = trackRender(clock);
                if (render != null && clock.getWindowVisibility() == View.VISIBLE && !isBackdropReady(render)) {
                    startWaiting();
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            unavailable = true;
            clear(clock);
            clear(date);
            Log.w(TAG, "nc notification glass glyphs unavailable", e);
        }
    }

    void setHeaderAlpha(float alpha) {
        float clamped = Math.max(0f, Math.min(1f, alpha));
        if (Float.compare(clamped, headerAlpha) == 0) return;
        headerAlpha = clamped;
        pushReveal();
    }

    void onHeaderAppear(TextView clock) {
        if (clock == null || !enabled() || unavailable || applied.isEmpty()) return;
        Object render = trackRender(clock);
        if (render == null) {
            finishRevealImmediate();
            return;
        }
        if (isBackdropReady(render)) {
            if (!revealing) finishRevealImmediate();
        } else if (!waitingBackdrop) {
            startWaiting();
        }
    }

    private void apply(TextView text, Material material) throws ReflectiveOperationException {
        if (text == null || !text.isAttachedToWindow()) return;
        Options current = options;
        Applied old = applied.get(text);
        if (old != null && material.equals(old.material()) && current.equals(old.options())) return;
        RuntimeShader shader = old == null ? shaderSource.create() : old.shader();
        NcTextGlassShader.Preset preset;
        if (old == null || material.style() != old.material().style() || current.blur() != old.options().blur()) {
            if (!applyPreset(text, material.style(), current.blur())) return;
            if (old == null) {
                // 后续初始化失败时也要释放已经设置的原生材质。
                applied.put(text, new Applied(material, current, null, shader));
                text.addOnAttachStateChangeListener(detach);
            }
            // 背景采样尚未就绪时继续走着色的回退路径，避免 HWUI 跳过 vibrancy 直接画原生纯色文字。
            setFallback(text, true);
            api.dynamicColors().invoke(null, text, false);
            preset = shaderSource.readPreset(text);
        } else {
            preset = old.preset();
        }
        shaderSource.configure(shader, preset, current, material.night());
        appliedRevealAlpha = effectiveRevealAlpha();
        appliedRevealFallback = revealFallback;
        shaderSource.setReveal(shader, appliedRevealAlpha, appliedRevealFallback);
        api.setVibrancy().invoke(text, shader, GLYPH_EFFECT);
        applied.put(text, new Applied(material, current, preset, shader));
        trackRender(text);
        text.invalidate();
        if (text.getParent() instanceof View parent) parent.invalidate();
        if (old == null) Log.i(TAG, "nc glass glyphs " + text.getClass().getSimpleName() + " material " + material.style());
    }

    private boolean applyPreset(TextView text, int style, float blur) throws ReflectiveOperationException {
        APPLYING_BLUR.set(blur);
        try {
            return Boolean.TRUE.equals(api.setMaterial().invoke(text, style, CONTENT_TYPE));
        } finally {
            APPLYING_BLUR.remove();
        }
    }

    private void setFallback(TextView text, boolean enable) {
        if (api == null || api.setFallback() == null) return;
        try {
            api.setFallback().invoke(text, enable);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "nc text glass fallback toggle failed", e);
        }
    }

    private void clear(TextView text) {
        if (text == null || applied.remove(text) == null) return;
        text.removeOnAttachStateChangeListener(detach);
        if (applied.isEmpty()) {
            cancelRevealLoop();
            waitingBackdrop = false;
            revealing = false;
            headerAlpha = 1f;
            backdropAlpha = 1f;
            appliedRevealAlpha = 1f;
            appliedRevealFallback = true;
            revealFallback = true;
        }
        try {
            setFallback(text, false);
            api.clearMaterial().invoke(text);
            text.invalidate();
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "nc notification glass glyph cleanup failed", e);
        }
    }

    private Object trackRender(View view) {
        BackdropApi b = resolveBackdropApi();
        if (b == null || view == null || !view.isAttachedToWindow()) return null;
        try {
            Object root = b.viewRoot().invoke(view);
            if (root == null) return null;
            Object render = b.blurRender().invoke(root);
            if (render == null) return null;
            if (trackedRender.get() != render) trackedRender = new WeakReference<>(render);
            installLifecycleHooks(b);
            return render;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private void installLifecycleHooks(BackdropApi b) {
        if (lifecycleHooked || module == null || b.onStart() == null || b.onStop() == null) return;
        lifecycleHooked = true;
        try {
            module.hook(b.onStop()).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                if (chain.getThisObject() == trackedRender.get()) {
                    runOnMain(this::onBackdropStopped);
                }
                return result;
            });
            module.hook(b.onStart()).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self == trackedRender.get()) {
                    runOnMain(() -> onBackdropStarted(self));
                }
                return result;
            });
        } catch (RuntimeException e) {
            Log.w(TAG, "nc text glass lifecycle hooks failed", e);
        }
    }

    private void runOnMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) action.run();
        else main.post(action);
    }

    private void onBackdropStopped() {
        if (!enabled() || applied.isEmpty()) return;
        cancelRevealLoop();
        waitingBackdrop = false;
        revealing = false;
        // 窗口隐藏时 LayerRecorder 会清空背景纹理；预先收起显隐门控，避免下次下拉首帧闪出无背景态。
        setRevealAll(0f, false);
    }

    private void onBackdropStarted(Object render) {
        if (!enabled() || applied.isEmpty()) return;
        if (isBackdropReady(render)) {
            finishRevealImmediate();
        } else {
            startWaiting();
        }
    }

    private boolean isBackdropReady(Object render) {
        if (render == null) return true;
        if (NcGlassBackdrop.hasActiveBackdrop(render)) return true;
        BackdropApi b = resolveBackdropApi();
        if (b == null) return true;
        try {
            Object state = b.state().get(render);
            if (state == null) return true;
            return b.layerDirtyOnce().getBoolean(state) || b.frameDrawnWithBackground().getBoolean(state);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return true;
        }
    }

    private void startWaiting() {
        waitingBackdrop = true;
        revealing = false;
        waitStartNs = 0L;
        setRevealAll(0f, false);
        postRevealFrame();
    }

    private void finishRevealImmediate() {
        cancelRevealLoop();
        waitingBackdrop = false;
        revealing = false;
        setRevealAll(1f, true);
    }

    private void postRevealFrame() {
        if (framePosted) return;
        framePosted = true;
        Choreographer.getInstance().postFrameCallback(revealTick);
    }

    private void cancelRevealLoop() {
        if (!framePosted) return;
        framePosted = false;
        Choreographer.getInstance().removeFrameCallback(revealTick);
    }

    private void onRevealFrame(long frameTimeNanos) {
        framePosted = false;
        if (!enabled() || applied.isEmpty()) {
            waitingBackdrop = false;
            revealing = false;
            return;
        }
        if (waitingBackdrop) {
            if (waitStartNs == 0L) waitStartNs = frameTimeNanos;
            Object render = trackedRender.get();
            if (isBackdropReady(render)) {
                waitingBackdrop = false;
                revealing = true;
                revealStartNs = frameTimeNanos;
                setRevealAll(0f, false);
                postRevealFrame();
                return;
            }
            if (frameTimeNanos - waitStartNs >= WAIT_TIMEOUT_NS) {
                waitingBackdrop = false;
                revealing = true;
                revealStartNs = frameTimeNanos;
                setRevealAll(0f, true);
                postRevealFrame();
                return;
            }
            postRevealFrame();
            return;
        }
        if (!revealing) return;
        float progress = (frameTimeNanos - revealStartNs) / (float) REVEAL_DURATION_NS;
        if (progress >= 1f) {
            finishRevealImmediate();
            return;
        }
        float t = Math.max(0f, progress);
        float ease = 1f - (1f - t) * (1f - t);
        setRevealAll(ease, revealFallback);
        postRevealFrame();
    }

    private void setRevealAll(float alpha, boolean allowFallback) {
        float clamped = Math.max(0f, Math.min(1f, alpha));
        boolean changed = Float.compare(clamped, backdropAlpha) != 0 || allowFallback != revealFallback;
        backdropAlpha = clamped;
        revealFallback = allowFallback;
        if (changed) pushReveal();
    }

    private float effectiveRevealAlpha() {
        return Math.max(0f, Math.min(1f, headerAlpha * backdropAlpha));
    }

    private void pushReveal() {
        float target = effectiveRevealAlpha();
        if (Float.compare(target, appliedRevealAlpha) == 0 && revealFallback == appliedRevealFallback) return;
        appliedRevealAlpha = target;
        appliedRevealFallback = revealFallback;
        if (api == null || applied.isEmpty()) return;
        for (Map.Entry<TextView, Applied> entry : applied.entrySet()) {
            TextView text = entry.getKey();
            Applied state = entry.getValue();
            if (text == null || state == null || state.shader() == null || !text.isAttachedToWindow()) continue;
            shaderSource.setReveal(state.shader(), target, revealFallback);
            try {
                api.setVibrancy().invoke(text, state.shader(), GLYPH_EFFECT);
                // 只向父级报损而不重建 TextView DisplayList，保留 HWUI 缓存的 sdfImage 避免每帧重算 JFA。
                ViewParent parent = text.getParent();
                if (parent != null && text.isLaidOut()) {
                    parent.onDescendantInvalidated(text, text);
                } else {
                    text.invalidate();
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "nc text glass reveal update failed", e);
            }
        }
    }

    private BackdropApi resolveBackdropApi() {
        if (backdropApiChecked) return backdropApi;
        backdropApiChecked = true;
        try {
            Method viewRoot = View.class.getMethod("getViewRootImpl");
            Method blurRender = viewRoot.getReturnType().getMethod("getVivoBlurRender");
            Class<?> renderClass = Class.forName("android.view.blur.VivoBlurRender");
            Field state = renderClass.getDeclaredField("mState");
            state.setAccessible(true);
            Class<?> stateClass = state.getType();
            Field dirtyOnce = stateClass.getDeclaredField("mLayerDirtyOnce");
            Field drawnWithBg = stateClass.getDeclaredField("mFrameDrawnWithBackground");
            dirtyOnce.setAccessible(true);
            drawnWithBg.setAccessible(true);
            Method onStart = renderClass.getDeclaredMethod("onStart");
            Method onStop = renderClass.getDeclaredMethod("onStop");
            onStart.setAccessible(true);
            onStop.setAccessible(true);
            backdropApi = new BackdropApi(viewRoot, blurRender, state, dirtyOnce, drawnWithBg, onStart, onStop);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "nc text glass backdrop sync unavailable", e);
        }
        return backdropApi;
    }

    private void resolve() throws ReflectiveOperationException {
        if (api != null) return;
        Class<?> controller = Class.forName("com.vivo.blur.VivoNotificationBlurController", false, systemUiLoader);
        Method setFallback = null;
        try {
            setFallback = View.class.getMethod("setMaterialTypeContentUseFallback", boolean.class);
        } catch (NoSuchMethodException ignored) {
        }
        api = new Api(controller.getMethod("getGlassStyle", View.class, int.class, boolean.class),
                controller.getMethod("setBlurDynamicColorParams", View.class, boolean.class),
                View.class.getMethod("setMaterialForce", int.class, int.class),
                setFallback,
                View.class.getMethod("setVibrancyEffect", RuntimeShader.class, int.class),
                View.class.getMethod("clearMaterial"));
    }
}
