package io.github.luze0y.fucsuperx;

import android.appwidget.AppWidgetHostView;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/** 只调整宿主渲染的小组件文字颜色，不处理图标、图表或位图内容。 */
final class LauncherWidgetText {
    private static final String TAG = "FucSuperX";
    private final XposedModule module;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WeakHashMap<TextView, Colors> live = new WeakHashMap<>();
    private final Class<?>[] extraHosts;
    private final Method states = optional(ColorStateList.class, "getStates");
    private final Method colors = optional(ColorStateList.class, "getColors");
    private TextView applying;  // only on the main thread
    private int white, black;
    private boolean loggedStateful;
    private final Runnable refresh = () -> {
        reload();
        for (TextView v : new ArrayList<>(live.keySet())) {
            if (v != null && v.isAttachedToWindow()) update(v);
        }
    };

    private static final class Colors {
        ColorStateList original, applied;
    }

    LauncherWidgetText(XposedModule module, List<Class<?>> hosts) {
        this.module = module;
        extraHosts = hosts == null ? new Class<?>[0] : hosts.toArray(new Class<?>[0]);
    }

    void install() {
        reload();
        hook("onAttachedToWindow");
        hook("onDetachedFromWindow");
        hook("onDraw", Canvas.class);
        hook("setTextColor", int.class);
        hook("setTextColor", ColorStateList.class);
        hook("setTextAppearance", int.class);
        hook("setTextAppearance", Context.class, int.class);
        Conf.subscribe(key -> {
            if (Conf.key(LauncherWidget.PROP_ON).equals(key) || Conf.key(WidgetTextColor.WHITE).equals(key)
                    || Conf.key(WidgetTextColor.BLACK).equals(key)) {
                main.removeCallbacks(refresh);
                main.post(refresh);
            }
        });
    }

    private void reload() {
        boolean enabled = "1".equals(Conf.get(LauncherWidget.PROP_ON, "0").trim());
        white = enabled ? WidgetTextColor.parse(Conf.get(WidgetTextColor.WHITE, WidgetTextColor.AUTO)) : 0;
        black = enabled ? WidgetTextColor.parse(Conf.get(WidgetTextColor.BLACK, WidgetTextColor.AUTO)) : 0;
    }

    private void hook(String name, Class<?>... args) {
        try {
            Method method = TextView.class.getDeclaredMethod(name, args);
            module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                TextView v = (TextView) chain.getThisObject();
                if (Looper.myLooper() != Looper.getMainLooper() || applying == v) return chain.proceed();
                if ("onDraw".equals(name)) {
                    if (white == 0 && black == 0) return chain.proceed();
                    Colors c = live.get(v);
                    if (c == null && !insideWidget(v)) return chain.proceed();
                    android.text.TextPaint paint = v.getPaint();
                    int original = paint.getColor();
                    if (c != null && c.applied != null && v.getTextColors() == c.applied
                            && original == v.getCurrentTextColor()) return chain.proceed();
                    int replacement = WidgetTextColor.replace(original, white, black);
                    if (replacement == original) return chain.proceed();
                    paint.setColor(replacement);
                    try {
                        return chain.proceed();
                    } finally {
                        paint.setColor(original);
                    }
                }
                Object result = chain.proceed();
                if ("onDetachedFromWindow".equals(name)) {
                    Colors old = live.remove(v);
                    if (old != null && old.applied != null && v.getTextColors() == old.applied) {
                        apply(v, old.original);
                    }
                } else if ("onAttachedToWindow".equals(name) || v.isAttachedToWindow()) {
                    update(v);
                }
                return result;
            });
        } catch (Throwable t) {
            Log.i(TAG, "widget text: hook unavailable: " + name);
        }
    }

    private boolean insideWidget(TextView v) {
        if (v instanceof EditText || v.getClass().getName().endsWith("$WidgetTitleTextView")) return false;
        for (View p = v; p.getParent() instanceof View parent; ) {
            if (parent instanceof AppWidgetHostView) return true;
            for (Class<?> host : extraHosts) {
                if (host != null && host.isInstance(parent)) return true;
            }
            p = parent;
        }
        return false;
    }

    private void update(TextView v) {
        Colors c = live.get(v);
        if (c == null) {
            // 即使当前是默认跟随系统，也要登记已挂载的小组件文字，后续改色/开启开关才能热生效。
            if (!insideWidget(v)) return;
            c = new Colors();
            live.put(v, c);
        }
        ColorStateList current = v.getTextColors();
        if (c.applied == null || current != c.applied) {
            c.original = current;
            c.applied = null;
        }
        if (c.original == null) return;
        ColorStateList next = translate(c.original);
        if (next.equals(current)) return;
        apply(v, next);
        c.applied = next == c.original ? null : v.getTextColors();
    }

    private void apply(TextView v, ColorStateList palette) {
        TextView previous = applying;
        applying = v;
        try {
            v.setTextColor(palette);
        } finally {
            applying = previous;
        }
    }

    private ColorStateList translate(ColorStateList source) {
        if (white == 0 && black == 0) return source;
        if (!source.isStateful()) {
            int color = source.getDefaultColor(), next = WidgetTextColor.replace(color, white, black);
            return next == color ? source : ColorStateList.valueOf(next);
        }
        if (states == null || colors == null) {
            if (!loggedStateful) {
                loggedStateful = true;
                Log.w(TAG, "widget text: ColorStateList state helpers unavailable, stateful colors unchanged");
            }
            return source;
        }
        try {
            int[][] specs = (int[][]) states.invoke(source);
            int[] old = (int[]) colors.invoke(source);
            int[] next = old.clone();
            for (int i = 0; i < next.length; i++) next[i] = WidgetTextColor.replace(next[i], white, black);
            return java.util.Arrays.equals(old, next) ? source : new ColorStateList(specs, next);
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!loggedStateful) {
                loggedStateful = true;
                Log.w(TAG, "widget text: ColorStateList state helpers unavailable: " + e);
            }
            // Never flatten pressed/disabled colors if this ROM does not expose the state list.
            return source;
        }
    }

    private static Method optional(Class<?> type, String name) {
        try {
            return type.getMethod(name);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        try {
            Method m = type.getDeclaredMethod(name);
            m.setAccessible(true);
            return m;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }
}
