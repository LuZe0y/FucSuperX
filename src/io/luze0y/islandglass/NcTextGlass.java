package io.luze0y.islandglass;

import android.content.res.Configuration;
import android.graphics.RuntimeShader;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

/** 在通知中心的文字笔画内渲染通知卡的玻璃预设。 */
final class NcTextGlass {
    private static final String TAG = "FucSuperX";
    private static final ThreadLocal<Float> APPLYING_BLUR = new ThreadLocal<>();
    private static final int CONTENT_TYPE = 2;
    private static final int GLYPH_EFFECT = 4;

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
    private record Api(Method style, Method dynamicColors, Method setMaterial,
                       Method setVibrancy, Method clearMaterial) {}

    private final ClassLoader systemUiLoader;
    private final NcTextGlassShader shaderSource = new NcTextGlassShader();
    private final Map<TextView, Applied> applied = new WeakHashMap<>();
    private final View.OnAttachStateChangeListener detach = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View view) {}
        @Override public void onViewDetachedFromWindow(View view) {
            clear((TextView) view);
        }
    };
    private volatile Options options;
    private boolean unavailable;
    private Api api;

    NcTextGlass(ClassLoader systemUiLoader) {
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
            apply(clock, material);
            apply(date, material);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            unavailable = true;
            clear(clock);
            clear(date);
            Log.w(TAG, "nc notification glass glyphs unavailable", e);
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
            api.dynamicColors().invoke(null, text, false);
            preset = shaderSource.readPreset(text);
        } else {
            preset = old.preset();
        }
        shaderSource.configure(shader, preset, current, material.night());
        api.setVibrancy().invoke(text, shader, GLYPH_EFFECT);
        applied.put(text, new Applied(material, current, preset, shader));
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

    private void clear(TextView text) {
        if (text == null || applied.remove(text) == null) return;
        text.removeOnAttachStateChangeListener(detach);
        try {
            api.clearMaterial().invoke(text);
            text.invalidate();
        } catch (ReflectiveOperationException e) {
            Log.w(TAG, "nc notification glass glyph cleanup failed", e);
        }
    }

    private void resolve() throws ReflectiveOperationException {
        if (api != null) return;
        Class<?> controller = Class.forName("com.vivo.blur.VivoNotificationBlurController", false, systemUiLoader);
        api = new Api(controller.getMethod("getGlassStyle", View.class, int.class, boolean.class),
                controller.getMethod("setBlurDynamicColorParams", View.class, boolean.class),
                View.class.getMethod("setMaterialForce", int.class, int.class),
                View.class.getMethod("setVibrancyEffect", RuntimeShader.class, int.class),
                View.class.getMethod("clearMaterial"));
    }
}
