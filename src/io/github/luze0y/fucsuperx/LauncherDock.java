package io.github.luze0y.fucsuperx;

import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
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
 *   com.bbk.launcher2.ui.hotseat.NinePatchInsideBlurView
 *       extends com.bbk.launcher2.ui.blur.NewBlurView
 *     - q(float)        第三层模糊遮罩 alpha（0~1，0.05 量化）→ 底板浓度
 *     - setColor(int)   九宫格底色（染色），可只改 alpha 通道
 *     - getRadius()     圆角 px（不要动）
 *     - p()             → c9.d.w(View, 圆角, false) → c9.d.x(View, F, Z, F)
 *                       x() 里 const-string "setDockViewMaterialEffect"，第 4 个 float 是模糊开关系数
 *   com.spacesystem.materialsdk.b（Material SDK builder，字段 a = 目标 View）
 *     - b0(float)       setMaterialAlpha → 整体不透明度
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
    private static final String DOCK = "com.bbk.launcher2.ui.hotseat.NinePatchInsideBlurView";
    private static final String DOCK_OLD = "com.bbk.launcher2.ui.hotseat.HotseatBlurView";

    private final XposedModule module;
    private volatile boolean on;
    private volatile float tintK = 1f, alphaK = 1f, blurK = 1f;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<View, float[]> last = new WeakHashMap<>(); // {maskAlpha, colorAlpha, builderAlpha, blurFactor}
    private final Map<View, Integer> lastColors = new WeakHashMap<>();
    private final Map<View, Object> dockBuilders = new WeakHashMap<>();
    private final Map<Class<?>, Boolean> classCache = new WeakHashMap<>();
    /** Material SDK builder -> 目标 View，避免每次取字段。 */
    private final Map<Object, View> builderViews = new WeakHashMap<>();
    private String dockClass = DOCK;
    private Method mQ, mSetColor, mBuilderAlpha, mDockMaterial;
    private Field fBuilderView;
    private volatile boolean logged;
    private volatile long hits;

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

    void install(ClassLoader cl) {
        load();
        Class<?> dock = null;
        for (String n : new String[]{DOCK, DOCK_OLD}) {
            try {
                dock = cl.loadClass(n);
                dockClass = n;
                break;
            } catch (Throwable ignored) {
            }
        }
        if (dock == null) {
            Log.i(TAG, "launcher dock: class not found, hooks skipped");
            return;
        }

        // 1. 第三层遮罩 alpha（浓度）
        try {
            Method q = dock.getDeclaredMethod("q", float.class);
            q.setAccessible(true);
            module.hook(q).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                View v = (View) chain.getThisObject();
                float raw = (Float) chain.getArg(0);
                if (!Float.isFinite(raw)) return chain.proceed();
                remember(v, 0, raw);
                if (!on || tintK == 1f) return chain.proceed();
                return chain.proceed(new Object[]{clampF(raw * tintK)});
            });
            mQ = q;
        } catch (Throwable t) {
            Log.w(TAG, "launcher dock: q(float) unavailable", t);
        }

        // 2. 九宫格底色：只缩放 alpha 通道
        try {
            Method sc = dock.getDeclaredMethod("setColor", int.class);
            sc.setAccessible(true);
            module.hook(sc).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                View v = (View) chain.getThisObject();
                int c = (Integer) chain.getArg(0);
                remember(v, 1, Color.alpha(c));
                lastColors.put(v, c);
                if (!on || tintK == 1f) return chain.proceed();
                int a = Math.max(0, Math.min(255, Math.round(Color.alpha(c) * tintK)));
                int out = (c & 0x00FFFFFF) | (a << 24);
                if (out == c) return chain.proceed();
                return chain.proceed(new Object[]{out});
            });
            mSetColor = sc;
        } catch (Throwable t) {
            Log.w(TAG, "launcher dock: setColor(int) unavailable", t);
        }

        // 3. Material SDK builder 的 setMaterialAlpha（整体不透明度），按 builder 的目标 View 判定 Dock
        try {
            Class<?> b = cl.loadClass("com.spacesystem.materialsdk.b");
            fBuilderView = b.getField("a");
            Method ba = b.getDeclaredMethod("b0", float.class);
            ba.setAccessible(true);
            module.hook(ba).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                Object a = chain.getArg(0);
                if (!(a instanceof Float) || fBuilderView == null) return chain.proceed();
                View v = builderViews.get(self);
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
                if (v == null || !isDock(v)) return chain.proceed();
                float raw = (Float) a;
                if (!Float.isFinite(raw)) return chain.proceed();
                dockBuilders.put(v, self);
                remember(v, 2, raw);
                if (!on || alphaK == 1f) return chain.proceed();
                return chain.proceed(new Object[]{clampF(raw * alphaK)});
            });
            mBuilderAlpha = ba;
        } catch (Throwable t) {
            Log.w(TAG, "launcher dock: Material.b0(float) unavailable", t);
        }

        // 4. 模糊开关系数：c9.d.x(View, float, boolean, float)，只在目标 View 是 Dock 时缩放第 4 个参数。
        //    类名随 ROM 混淆变化，找不到就跳过（此时只保留浓度 / 不透明度）。
        try {
            Class<?> d = cl.loadClass("c9.d");
            Method x = d.getDeclaredMethod("x", View.class, float.class, boolean.class, float.class);
            x.setAccessible(true);
            module.hook(x).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object a0 = chain.getArg(0);
                if (!(a0 instanceof View) || !isDock((View) a0)) return chain.proceed();
                Object a3 = chain.getArg(3);
                if (!(a3 instanceof Float)) return chain.proceed();
                float raw = (Float) a3;
                if (!Float.isFinite(raw)) return chain.proceed();
                remember((View) a0, 3, raw);
                if (!on || blurK == 1f) return chain.proceed();
                return chain.proceed(new Object[]{chain.getArg(0), chain.getArg(1), chain.getArg(2),
                        clampF(raw * blurK)});
            });
            mDockMaterial = x;
        } catch (Throwable t) {
            Log.i(TAG, "launcher dock: dock material hook skipped (" + t.getClass().getSimpleName() + ")");
        }

        replay = () -> {
            load();
            int n = 0;
            for (Map.Entry<View, float[]> e : last.entrySet()) {
                View v = e.getKey();
                float[] r = e.getValue();
                if (v == null) continue;
                try {
                    if (mQ != null && Float.isFinite(r[0])) { mQ.invoke(v, r[0]); n++; }
                    Integer color = lastColors.get(v);
                    if (mSetColor != null && color != null) { mSetColor.invoke(v, color); n++; }
                    Object builder = dockBuilders.get(v);
                    if (mBuilderAlpha != null && builder != null && Float.isFinite(r[2])) {
                        mBuilderAlpha.invoke(builder, r[2]);
                        n++;
                    }
                } catch (Throwable ignored) {
                }
            }
            Log.i(TAG, "launcher dock: reapply on=" + on + " tint=" + tintK + " alpha=" + alphaK
                    + " blur=" + blurK + " hosts=" + last.size() + " calls=" + n);
        };
        Conf.subscribe(k -> {
            String key = Conf.key(k);
            if ("dock_on".equals(key) || "dock_tint".equals(key)
                    || "dock_alpha".equals(key) || "dock_blur".equals(key)) {
                main.removeCallbacks(replay);
                main.postDelayed(replay, 80);
            }
        });
        Log.i(TAG, "launcher dock: installed class=" + dockClass + " q=" + (mQ != null)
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
        boolean hit = false;
        for (Class<?> k = c; k != null && k != View.class; k = k.getSuperclass()) {
            if (k.getName().equals(dockClass) || k.getName().equals(DOCK) || k.getName().equals(DOCK_OLD)) {
                hit = true;
                break;
            }
        }
        classCache.put(c, hit);
        return hit;
    }

    private void remember(View v, int idx, float raw) {
        float[] r = last.get(v);
        if (r == null) {
            r = new float[]{Float.NaN, Float.NaN, Float.NaN, Float.NaN};
            last.put(v, r);
        }
        r[idx] = raw;
        if (!logged) {
            logged = true;
            Log.i(TAG, "launcher dock: first hit idx=" + idx + " raw=" + raw + " class=" + v.getClass().getName());
        }
        hits++;
    }
}