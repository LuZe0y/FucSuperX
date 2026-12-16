package io.github.luze0y.fucsuperx;

import android.content.pm.ApplicationInfo;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * 桌面 Dock 支持（OriginOS 桌面 com.bbk.launcher2）。
 *
 * 只调 ROM 自己那块 Dock 背景视图的参数，不接管绘制、不引入外部渲染。
 * 与 LiquidVivo 的做法不同：这里不套它的玻璃 Drawable，只在本模块已有「倍数」体系上
 * 调节 Dock 的浓度 / 不透明度 / 模糊强度。
 *
 * 真机（launcher 16.0.0.x，classes2.dex / classes3.dex）核对过的 hook 点：
 *   NinePatchInsideBlurView / HotseatBlurView（extends NewBlurView）
 *     - q(float)        第三层模糊遮罩 alpha（0~1，0.05 量化）→ 底板浓度
 *     - setColor(int)   九宫格底色（染色），可只改 alpha 通道
 *     - getRadius()     圆角 px（不要动）
 *     - p()             → c9.d.w(View, 圆角, false) → c9.d.x(View, F, Z, F)
 *                       x() 里 const-string "setDockViewMaterialEffect"，第 4 个 float 是模糊开关系数
 *   com.spacesystem.materialsdk.b（Material SDK builder，字段 a = 目标 View）
 *     - b0(float)       setMaterialAlpha → 整体不透明度
 *
 * 以上混淆/随版本漂移的类与方法由 {@link LauncherDex} 用 DexKit 特征定位并缓存；
 * 稳定未混淆的固定回退路径也保留在 LauncherDex 中。
 *
 * 键（persist.land.*）：
 *   dock_on     1 开 / 0 关（默认 0）
 *   dock_tint   浓度倍数（同乘遮罩 alpha 与底色 alpha，0~3，默认 1）
 *   dock_alpha  整体不透明度倍数（0~1，默认 1）
 *   dock_blur   模糊强度（0~1，1 = 系统原值；只往下降，避免越过 ROM 上限）
 */
final class LauncherDock {
    static final String PKG = "com.bbk.launcher2";
    static final String PROP_ON = "persist.land.dock_on";
    private static final String TAG = "FucSuperX";
    private static final String[] CONF_KEYS = {"dock_on", "dock_tint", "dock_alpha", "dock_blur"};

    private final XposedModule module;
    private volatile boolean on;
    private volatile float tintK = 1f, alphaK = 1f, blurK = 1f;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<View, State> states = new WeakHashMap<>();
    private final Map<Class<?>, Boolean> classCache = new WeakHashMap<>();
    /** Material SDK builder -> 目标 View，避免每次取字段。 */
    private final Map<Object, View> builderViews = new WeakHashMap<>();
    private Class<?> dockClass;
    private Method mQ, mSetColor, mBuilderAlpha, mDockMaterial;
    private Field fBuilderView;
    private boolean blurStatic;
    private volatile boolean logged;

    private static final class State {
        float mask = Float.NaN;
        int color;
        boolean hasColor;
        float builderAlpha = Float.NaN;
        Object builder;
        float blurA1;
        boolean blurA2;
        float blurRaw = Float.NaN;
        Object blurReceiver;
    }

    LauncherDock(XposedModule module) {
        this.module = module;
    }

    private static float num(String key, float def, float min, float max) {
        String v = Conf.get("persist.land." + key, String.valueOf(def));
        try {
            float f = Float.parseFloat(v == null ? "" : v.trim());
            return Float.isFinite(f) ? Math.max(min, Math.min(max, f)) : def;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private void load() {
        on = !"0".equals(Conf.get(PROP_ON, "0").trim());
        tintK = num("dock_tint", 1f, 0f, 3f);
        alphaK = num("dock_alpha", 1f, 0f, 1f);
        blurK = num("dock_blur", 1f, 0f, 1f);
    }

    private Runnable replay;

    void install(ClassLoader cl, ApplicationInfo ai) {
        load();
        LauncherDex.Targets targets = LauncherDex.get(module, cl, ai);
        dockClass = targets.dockClass;
        if (dockClass == null) {
            Log.i(TAG, "launcher dock: class not found, hooks skipped");
            return;
        }
        mQ = targets.dockMask;
        mSetColor = targets.dockColor;
        mBuilderAlpha = targets.materialAlpha;
        fBuilderView = targets.materialView;
        mDockMaterial = targets.materialBlur;
        blurStatic = mDockMaterial != null && Modifier.isStatic(mDockMaterial.getModifiers());

        // 1. 第三层遮罩 alpha（浓度）
        if (mQ != null) {
            try {
                module.hook(mQ).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    View v = (View) chain.getThisObject();
                    float raw = (Float) chain.getArg(0);
                    if (!Float.isFinite(raw)) return chain.proceed();
                    rememberMask(v, raw);
                    if (!on || tintK == 1f) return chain.proceed();
                    return chain.proceed(new Object[]{clampF(raw * tintK)});
                });
            } catch (Throwable t) {
                Log.w(TAG, "launcher dock: q(float) hook failed", t);
            }
        }

        // 2. 九宫格底色：只缩放 alpha 通道
        if (mSetColor != null) {
            try {
                module.hook(mSetColor).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    View v = (View) chain.getThisObject();
                    int c = (Integer) chain.getArg(0);
                    rememberColor(v, c);
                    if (!on || tintK == 1f) return chain.proceed();
                    int a = Math.max(0, Math.min(255, Math.round(Color.alpha(c) * tintK)));
                    int out = (c & 0x00FFFFFF) | (a << 24);
                    if (out == c) return chain.proceed();
                    return chain.proceed(new Object[]{out});
                });
            } catch (Throwable t) {
                Log.w(TAG, "launcher dock: setColor(int) hook failed", t);
            }
        }

        // 3. Material SDK builder 的 setMaterialAlpha（整体不透明度），按 builder 的目标 View 判定 Dock
        if (mBuilderAlpha != null && fBuilderView != null) {
            try {
                module.hook(mBuilderAlpha).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object self = chain.getThisObject();
                    Object a = chain.getArg(0);
                    if (!(a instanceof Float)) return chain.proceed();
                    View v;
                    synchronized (builderViews) {
                        v = builderViews.get(self);
                        if (v == null) {
                            try {
                                Object o = fBuilderView.get(self);
                                if (o instanceof View) {
                                    v = (View) o;
                                    builderViews.put(self, v);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    if (v == null || !isDock(v)) return chain.proceed();
                    float raw = (Float) a;
                    if (!Float.isFinite(raw)) return chain.proceed();
                    rememberBuilder(v, self, raw);
                    if (!on || alphaK == 1f) return chain.proceed();
                    return chain.proceed(new Object[]{clampF(raw * alphaK)});
                });
            } catch (Throwable t) {
                Log.w(TAG, "launcher dock: material alpha hook failed", t);
            }
        }

        // 4. 模糊开关系数：x(View, float, boolean, float)，只在目标 View 是 Dock 时缩放第 4 个参数。
        if (mDockMaterial != null) {
            try {
                module.hook(mDockMaterial).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object a0 = chain.getArg(0);
                    if (!(a0 instanceof View)) return chain.proceed();
                    if (!isDock((View) a0)) return chain.proceed();
                    Object a3 = chain.getArg(3);
                    if (!(a3 instanceof Float)) return chain.proceed();
                    float raw = (Float) a3;
                    if (!Float.isFinite(raw)) return chain.proceed();
                    Object receiver = blurStatic ? null : chain.getThisObject();
                    Object a1 = chain.getArg(1);
                    Object a2 = chain.getArg(2);
                    rememberBlur((View) a0, receiver, a1, a2, raw);
                    if (!on || blurK == 1f) return chain.proceed();
                    return chain.proceed(new Object[]{chain.getArg(0), chain.getArg(1), chain.getArg(2),
                            clampF(raw * blurK)});
                });
            } catch (Throwable t) {
                Log.i(TAG, "launcher dock: dock material hook skipped (" + t.getClass().getSimpleName() + ")");
            }
        }

        // 5. 桌面重建/销毁时清理 Dock 状态与 builder 引用，避免 View-State-builder 互相强引用泄漏。
        try {
            Method detach = View.class.getDeclaredMethod("onDetachedFromWindow");
            module.hook(detach).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                if (self instanceof View view && isDock(view)) cleanup(view);
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "launcher dock: detach cleanup hook unavailable", t);
        }

        replay = () -> {
            load();
            List<Map.Entry<View, State>> snapshot;
            synchronized (states) {
                snapshot = new ArrayList<>(states.entrySet());
            }
            int n = 0;
            for (Map.Entry<View, State> e : snapshot) {
                View v = e.getKey();
                State s = e.getValue();
                if (v == null || s == null || !v.isAttachedToWindow()) continue;
                if (mQ != null && Float.isFinite(s.mask)) {
                    try {
                        mQ.invoke(v, s.mask);
                        n++;
                    } catch (Throwable ignored) {
                    }
                }
                if (mSetColor != null && s.hasColor) {
                    try {
                        mSetColor.invoke(v, s.color);
                        n++;
                    } catch (Throwable ignored) {
                    }
                }
                if (mBuilderAlpha != null && s.builder != null && Float.isFinite(s.builderAlpha)) {
                    try {
                        mBuilderAlpha.invoke(s.builder, s.builderAlpha);
                        n++;
                    } catch (Throwable ignored) {
                    }
                }
                if (mDockMaterial != null && Float.isFinite(s.blurRaw)) {
                    if (!blurStatic && s.blurReceiver == null) continue;
                    try {
                        mDockMaterial.invoke(s.blurReceiver, v, s.blurA1, s.blurA2, s.blurRaw);
                        n++;
                    } catch (Throwable ignored) {
                    }
                }
            }
            Log.i(TAG, "launcher dock: reapply on=" + on + " tint=" + tintK + " alpha=" + alphaK
                    + " blur=" + blurK + " hosts=" + snapshot.size() + " calls=" + n);
        };
        Conf.subscribe(k -> {
            String key = Conf.key(k);
            for (String target : CONF_KEYS) {
                if (target.equals(key)) {
                    main.removeCallbacks(replay);
                    main.postDelayed(replay, 80);
                    return;
                }
            }
        });
        Log.i(TAG, "launcher dock: installed class=" + dockClass.getName() + " q=" + (mQ != null)
                + " color=" + (mSetColor != null) + " alpha=" + (mBuilderAlpha != null)
                + " material=" + (mDockMaterial != null));
    }

    private static float clampF(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private boolean isDock(View v) {
        Class<?> c = v.getClass();
        Boolean cached = classCache.get(c);
        if (cached != null) return cached;
        boolean hit = dockClass != null && dockClass.isAssignableFrom(c);
        classCache.put(c, hit);
        return hit;
    }

    private State state(View v) {
        synchronized (states) {
            State s = states.get(v);
            if (s == null) {
                s = new State();
                states.put(v, s);
            }
            return s;
        }
    }

    private void rememberMask(View v, float raw) {
        state(v).mask = raw;
        logFirst("mask", raw, v);
    }

    private void rememberColor(View v, int color) {
        State s = state(v);
        s.color = color;
        s.hasColor = true;
        logFirst("color", color, v);
    }

    private void rememberBuilder(View v, Object builder, float raw) {
        State s = state(v);
        s.builderAlpha = raw;
        s.builder = builder;
        logFirst("alpha", raw, v);
    }

    private void rememberBlur(View v, Object receiver, Object a1, Object a2, float raw) {
        State s = state(v);
        s.blurRaw = raw;
        s.blurA1 = a1 instanceof Number ? ((Number) a1).floatValue() : 0f;
        s.blurA2 = Boolean.TRUE.equals(a2);
        s.blurReceiver = receiver;
        logFirst("blur", raw, v);
    }

    private void cleanup(View v) {
        synchronized (states) {
            states.remove(v);
        }
        synchronized (builderViews) {
            for (Iterator<Map.Entry<Object, View>> it = builderViews.entrySet().iterator(); it.hasNext(); ) {
                if (it.next().getValue() == v) it.remove();
            }
        }
    }

    private void logFirst(String label, float raw, View v) {
        if (!logged) {
            logged = true;
            Log.i(TAG, "launcher dock: first hit " + label + "=" + raw + " class=" + v.getClass().getName());
        }
    }
}
