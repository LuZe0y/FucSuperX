package io.github.luze0y.fucsuperx;

import android.content.pm.ApplicationInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * 系统液态玻璃调节：作用于 SystemUI / 插件主进程内除原子岛以外的全部材质
 * （控制中心、通知中心、通知、锁屏通知等），并可选作用于智慧桌面与连接中心的原生材质。
 * 原子岛跑在 :island 独立进程，不安装本 Hook。
 *
 * 1. BlurMaterial.resolveGlassEffectBlurGeometryByStyle(geometry, style)：液态玻璃预设 401~434
 *    解析后按倍数缩放模糊 / 饱和 / 染色层 / 折射 / 边缘高光。每个几何对象记住「原值」和「上次写出值」：
 *    解析器没重写的字段从原值重新计算，所以重复解析不会叠乘，倍数改回 1 也能恢复原样。
 * 2. VivoViewImpl.setMaterialCustomized(10 参 / 13 参 / 14 参)：所有自定义材质的汇合点（重载互相转调时只处理最外层）。
 *    style 401~434 用液态玻璃倍数，style 0（控制中心等三层材质）用「样式 0」倍数，其他预设不动。
 *    取不到当前 style 时用该位置最近一次 setMaterialForce 的 style 兜底。
 * 3. getGlassEffectParamsByStyle 内部解析不缩放：OriginUI 取这份参数后会走 setMaterialCustomized(Bundle)，
 *    由 2 统一缩放一次，避免双重生效。
 * 4. 实时生效：记录每个材质最近一次 setMaterialForce / setMaterialCustomized 的原始参数，
 *    配置变更后在 View 线程重放一遍，已显示的界面立即套用新倍数，无需重启 SystemUI。
 * 5. 排除音量面板（按键调出的 VOLUME_OVERLAY 窗口）：其材质保持系统原样，不缩放、不记录。
 * 6. 排除其他系统弹窗（sysglass_excl_other，默认开）：材质所在窗口不是通知栏 / 控制中心 / 锁屏
 *    （NOTIFICATION_SHADE）或状态栏时保持系统原样，例如指纹验证弹窗（BiometricPrompt）、
 *    小窗 / 分屏菜单（Split ListPopMenu）、原子工作台 / 小窗常驻入口（RESIDENT_ENTRANCE）。仍记录原始调用，开关切换可实时生效。
 *    材质设置时 View 还没挂到窗口则先按普通处理，挂上窗口后判定需要排除再用原始参数重放一次。
 * 7. 状态栏胶囊（SbCapsule）的背景视图与音量面板同样处理：它的参数由自己的页面独立调节。
 *
 * 键（远程偏好 / persist.land.*），倍数 1 = 系统原值：
 *   sysglass             1 开 / 0 关（关闭即完全不干预）
 *   sysglass_excl_other  1=排除通知栏 / 控制中心 / 锁屏以外的系统弹窗（默认），0=一并调节
 *   sysglass_tint        染色层不透明度（材质强度）     sysglass_blur     模糊半径
 *   sysglass_sat         饱和度                         sysglass_alpha    最终不透明度
 *   sysglass_refr        折射强度                       sysglass_refr_r   折射范围
 *   sysglass_light       边缘高光强度                   sysglass_light_w  边缘高光宽度
 *   sysglass_zero_tint   样式 0 染色层不透明度          sysglass_zero_blur 样式 0 模糊半径
 *   sysglass_bg_blur     下拉通知 / 控制中心背后的全屏背景模糊（SystemUI 与插件 APK 的 VivoDynamicBlurBg.setBlurRadius，0~1 比例，结果上限 1）
 *   sysglass_bg_no_scale 1=关闭下拉背景缩放（SystemUI 与插件 APK 的 setMaterialScale 锁定 1.0，消除四周镜像收缩，默认），0=系统原样（独立于 sysglass 总开关）
 *   sysglass_apps        1=对智慧桌面和连接中心应用的原生材质应用上述倍数（默认关闭）
 */
final class SystemGlass {
    static final String PROP_BG_NO_SCALE = "persist.land.sysglass_bg_no_scale";
    private static final String KEY_BG_NO_SCALE = "sysglass_bg_no_scale";
    private static final String TAG = "FucSuperX";
    private static final int GLASS_MIN = 401, GLASS_MAX = 434;
    private static final int MAX_POS = 8;
    // 与 factor() 下标一一对应
    private static final String[] GEO = {"mBlurRadius", "mSaturation", "mMaskOpacity_1", "mMaskOpacity_2",
            "mMaskOpacity_3", "mFinalOpacity", "mRefractionIntensity", "mRefractionRange", "mLight1Intensity",
            "mLight1StrokeWidth"};
    // VivoViewImpl 中各 materialPositionType 对应的几何字段（contentType 0 走窗口模糊缓存）
    private static final String[] POS_GEO = {"mBlurGeometry", "mForegroundBlurGeometry", "mBackgroundBlurGeometry",
            "mAfterBackgroundBlurGeometry", "mAfterForegroundBlurGeometry"};
    private static final ThreadLocal<Boolean> IN_PARAMS = ThreadLocal.withInitial(() -> false);
    private static final ThreadLocal<Integer> C_DEPTH = ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Boolean> SKIP = ThreadLocal.withInitial(() -> false);
    private static final int TYPE_VOLUME_OVERLAY = 2020; // WindowManager.LayoutParams.TYPE_VOLUME_OVERLAY
    private static final int TYPE_STATUS_BAR = 2000, TYPE_NOTIFICATION_SHADE = 2040;
    // 材质所在窗口的分类：普通（通知栏 / 控制中心 / 锁屏 / 状态栏）、音量面板、其他系统弹窗、尚未挂到窗口
    private static final int CAT_UNKNOWN = -1, CAT_NORMAL = 0, CAT_VOLUME = 1, CAT_OTHER = 2;

    /** 每个 VivoViewImpl 各位置最近一次的原始调用（缩放前）。 */
    private static final class Rec {
        final int[] style = new int[MAX_POS];
        final Object[][] force = new Object[MAX_POS][];
        final Method[] fm = new Method[MAX_POS];
        final Method[] cm = new Method[MAX_POS];
        final Object[][] cargs = new Object[MAX_POS][];

        Rec() {
            Arrays.fill(style, -1);
        }
    }

    /** 几何对象各字段的原值与上次写出值。 */
    private static final class GeoState {
        final float[] orig, out;

        GeoState(int n) {
            orig = new float[n];
            out = new float[n];
        }
    }

    private final XposedModule module;
    private final boolean appGlassHost;
    private volatile boolean on = true;
    private volatile float tint = 1, blur = 1, sat = 1, alpha = 1, refr = 1, refrR = 1, light = 1, lightW = 1;
    private volatile float zTint = 1, zBlur = 1;

    private Field[] geo;
    private Field fStyle, fSfGeo, fContentType, fView;
    private final Field[] posGeo = new Field[POS_GEO.length];
    private Method mForce;

    private final Map<Object, Rec> recs = new WeakHashMap<>();
    private final Map<Object, Integer> cats = new WeakHashMap<>(); // 已挂到窗口的材质 -> 分类
    private final Map<View, Boolean> attachWatch = new WeakHashMap<>(); // 等待挂到窗口后再判定的 View
    private final java.util.Set<String> loggedExcl = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private volatile boolean exclOther = true;
    private final Map<Object, GeoState> geoStates = new WeakHashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable replayAll = this::replayAll;

    // 下拉面板背景模糊：VivoDynamicBlurBg 实例 -> 最近一次系统传入的原始值
    private static volatile SystemGlass instance;
    private volatile float bgBlur = 1;
    // 背景模糊倍数下限：传给 VivoDynamicBlurBg.setBlurRadius 的值变成 0 会导致 SystemUI 崩溃
    private static final float BG_BLUR_MIN = 0.05f;
    private final List<BgHook> bgHooks = new CopyOnWriteArrayList<>();

    /** 单个 VivoDynamicBlurBg 类（SystemUI 或插件 APK）的背景模糊 / 缩放 Hook 状态。 */
    private static final class BgHook {
        final Class<?> cls;
        final Method blurSet, scaleSet;
        final Map<Object, Float> blurLast = Collections.synchronizedMap(new WeakHashMap<>());
        final Map<Object, Float> scaleLast = Collections.synchronizedMap(new WeakHashMap<>());

        BgHook(Class<?> cls, Method blurSet, Method scaleSet) {
            this.cls = cls;
            this.blurSet = blurSet;
            this.scaleSet = scaleSet;
        }
    }
    // 关闭下拉面板背景缩放（默认开启，独立于 sysglass 总开关）：VivoDynamicBlurBg 实例 -> 最近一次原始 scale
    private volatile boolean bgNoScale = true;
    private final Runnable replayBgScaleTask = () -> {
        int n = replayBgScale();
        Log.i(TAG, "system glass bg scale live reapply x" + n + " (noScale=" + bgNoScale + ")");
    };

    SystemGlass(XposedModule module, boolean appGlassHost) {
        this.module = module;
        this.appGlassHost = appGlassHost;
    }

    /** SystemUI 及插件的非原子岛进程。 */
    static boolean wants(String process) {
        if (process == null || process.endsWith(":island")) return false;
        return process.startsWith("com.android.systemui") || process.startsWith("com.vivo.systemuiplugin")
                || "com.vivo.hiboard".equals(process)
                || "com.vivo.connbase.connectcenter".equals(process);
    }

    /** 按当前系统玻璃背景模糊倍数换算 VivoDynamicBlurBg.setBlurRadius 的实际有效值。 */
    static float scaleBgBlurRadius(float raw) {
        if (raw <= 0f || Float.isNaN(raw)) return raw;
        SystemGlass sg = instance;
        float k;
        if (sg != null) {
            k = sg.on ? sg.bgBlur : 1f;
        } else if ("0".equals(Conf.get("persist.land.sysglass", "1").trim())) {
            k = 1f;
        } else {
            k = Math.max(BG_BLUR_MIN, num("sysglass_bg_blur", 5f));
        }
        if (k == 1f) return raw;
        return Math.min(1f, Math.max(raw * BG_BLUR_MIN, raw * k));
    }

    void install() throws Throwable {
        instance = this;
        load();
        Conf.subscribe(k -> {
            if (k != null && k.startsWith("sysglass") && !"sysglass_panel_fps".equals(k)) {
                load();
                Log.i(TAG, "system glass config changed: " + k);
                if (KEY_BG_NO_SCALE.equals(k)) {
                    main.removeCallbacks(replayBgScaleTask);
                    main.post(replayBgScaleTask);
                    return;
                }
                main.removeCallbacks(replayAll); // 连续拖动滑块时合并为一次重放
                main.postDelayed(replayAll, 80);
            }
        });

        Class<?> bm = Class.forName("android.view.blur.BlurMaterial");
        Method resolve = null, params = null;
        for (Method x : bm.getDeclaredMethods()) {
            if (!Modifier.isStatic(x.getModifiers())) continue;
            if (x.getName().equals("resolveGlassEffectBlurGeometryByStyle") && x.getParameterCount() == 2) resolve = x;
            else if (x.getName().equals("getGlassEffectParamsByStyle") && x.getParameterCount() == 1) params = x;
        }
        if (resolve == null) throw new NoSuchMethodException("resolveGlassEffectBlurGeometryByStyle");

        Class<?> gc = resolve.getParameterTypes()[0];
        geo = new Field[GEO.length];
        for (int i = 0; i < GEO.length; i++) {
            try {
                Field f = gc.getField(GEO[i]);
                if (f.getType() == float.class) geo[i] = f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        try {
            fStyle = gc.getField("mStyle");
        } catch (NoSuchFieldException ignored) {
        }

        module.hook(resolve).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object g = chain.getArg(0);
            Object s = chain.getArg(1);
            if (IN_PARAMS.get() || g == null || !(s instanceof Integer)) return chain.proceed();
            int style = (Integer) s;
            if (style < GLASS_MIN || style > GLASS_MAX) return chain.proceed();
            Object r = chain.proceed();
            if (SKIP.get()) {
                restore(g);
                return r;
            }
            Float textBlur = NcTextGlass.applyingBlur();
            if (textBlur == null) {
                scale(g);
            } else if (geo[0] != null && textBlur != 1f) {
                geo[0].setFloat(g, geo[0].getFloat(g) * textBlur);
            }
            return r;
        });

        if (params != null) {
            module.hook(params).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                boolean prev = IN_PARAMS.get();
                IN_PARAMS.set(true);
                try {
                    return chain.proceed();
                } finally {
                    IN_PARAMS.set(prev);
                }
            });
        }

        Class<?> vi = Class.forName("android.view.VivoViewImpl");
        fSfGeo = findField(vi, "mSFBlurGeometryCache");
        fContentType = findField(vi, "mMaterialContentType");
        fView = findField(vi, "mView");
        for (int i = 0; i < POS_GEO.length; i++) posGeo[i] = findField(vi, POS_GEO[i]);
        int n = hookCustomized(vi);
        hookForce(vi);
        Log.i(TAG, "system glass hooks installed (customized x" + n + ", live reapply)");
    }

    /** SystemUI 主进程 ClassLoader 就绪后安装其自带的 VivoDynamicBlurBg Hook。 */
    void installSysui(ClassLoader cl, ApplicationInfo ai) {
        installBg(cl, ai, false);
    }

    /** 插件 APK（SystemUIPlugin）的 VivoDynamicBlurBg；在插件进程或 SystemUI 动态加载插件时调用。 */
    void installPluginBg(ClassLoader cl, ApplicationInfo ai) {
        installBg(cl, ai, true);
    }

    private void installBg(ClassLoader cl, ApplicationInfo ai, boolean plugin) {
        SystemUiDex.Targets t = SystemUiDex.resolve(module, cl, ai, plugin);
        if (t.bgClass == null) {
            Log.w(TAG, "system glass bg class not found (plugin=" + plugin + ")");
            return;
        }
        BgHook hook;
        synchronized (bgHooks) {
            for (BgHook h : bgHooks) {
                if (h.cls == t.bgClass) return;
            }
            hook = new BgHook(t.bgClass, t.blurSet, t.scaleSet);
            bgHooks.add(hook);
        }
        boolean blurInstalled = false, scaleInstalled = false;
        if (t.blurSet != null) {
            try {
                t.blurSet.setAccessible(true);
                module.hook(t.blurSet).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object self = chain.getThisObject();
                    Object a = chain.getArg(0);
                    if (self == null || !(a instanceof Float)) return chain.proceed();
                    float raw = (Float) a;
                    hook.blurLast.put(self, raw);
                    float k = on ? bgBlur : 1f;
                    if (k == 1f || raw <= 0f || Float.isNaN(raw)) return chain.proceed();
                    return chain.proceed(new Object[]{Math.min(1f, Math.max(raw * BG_BLUR_MIN, raw * k))});
                });
                blurInstalled = true;
                Log.i(TAG, "system glass bg blur hook installed: " + t.bgClass.getName());
            } catch (Throwable e) {
                Log.w(TAG, "system glass bg blur hook failed: " + t.bgClass.getName(), e);
            }
        }
        if (t.scaleSet != null) {
            try {
                t.scaleSet.setAccessible(true);
                module.hook(t.scaleSet).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    boolean forceOne = false;
                    try {
                        Object self = chain.getThisObject();
                        Object a = chain.getArg(0);
                        if (self != null && hook.cls.isInstance(self) && a instanceof Float) {
                            float raw = (Float) a;
                            if (Float.isFinite(raw)) {
                                hook.scaleLast.put(self, raw);
                                forceOne = bgNoScale && raw != 1.0f;
                            }
                        }
                    } catch (Throwable ex) {
                        Log.w(TAG, "system glass bg scale intercept failed", ex);
                    }
                    return forceOne ? chain.proceed(new Object[]{1.0f}) : chain.proceed();
                });
                scaleInstalled = true;
                Log.i(TAG, "system glass bg scale hook installed (noScale=" + bgNoScale
                        + ", cls=" + t.bgClass.getName() + ")");
            } catch (Throwable e) {
                Log.w(TAG, "system glass bg scale hook failed: " + t.bgClass.getName(), e);
            }
        }
        // Only open the caller path after both existing private setter hooks are registered.
        if (blurInstalled && scaleInstalled) deoptBgCallers(t.bgClass);
    }

    // These exact callers invoke the private setters in the inspected host/plugin APKs.
    // ART inlining is a candidate explanation, not an observed runtime root cause.
    // Do not hook callers or rewrite their arguments: that would multiply blur twice.
    private void deoptBgCallers(Class<?> cls) {
        String name = cls.getName();
        boolean host = name.equals("com.vivo.systemui.statusbar.panel.background.VivoDynamicBlurBg");
        boolean plugin = name.equals("com.vivo.systemuiplugin.systemui.statusbar.panel.background.VivoDynamicBlurBg");
        if (!host && !plugin) return;
        String[] callers = plugin
                ? new String[]{"updateBgViewAlpha", "updateBgViewHeight"}
                : new String[]{"updateBgViewAlpha"};
        for (String caller : callers) {
            try {
                // Declared only: never deopt an inherited or unrelated fallback method.
                Method m = cls.getDeclaredMethod(caller, float.class);
                int flags = m.getModifiers();
                if (m.getReturnType() != void.class || Modifier.isStatic(flags)
                        || Modifier.isAbstract(flags) || Modifier.isNative(flags)) continue;
                boolean ok = module.deoptimize(m);
                Log.i(TAG, "BG_CALLER_DEOPT " + name + "#" + caller + "(F)V result=" + ok);
            } catch (Throwable e) {
                // A missing caller/unsupported ART operation must not abort other installation.
                Log.w(TAG, "BG_CALLER_DEOPT failed " + name + "#" + caller, e);
            }
        }
    }

    private int replayBg() {
        int n = 0;
        for (BgHook h : bgHooks) {
            Method m = h.blurSet;
            if (m == null) continue;
            List<Object> objs = new ArrayList<>();
            List<Float> vals = new ArrayList<>();
            synchronized (h.blurLast) {
                for (Map.Entry<Object, Float> e : h.blurLast.entrySet()) {
                    Object obj = e.getKey();
                    Float val = e.getValue();
                    if (obj != null && val != null) {
                        objs.add(obj);
                        vals.add(val);
                    }
                }
            }
            for (int i = 0; i < objs.size(); i++) {
                try {
                    m.invoke(objs.get(i), vals.get(i));
                } catch (Throwable ex) {
                    Log.w(TAG, "system glass bg blur reapply failed", ex);
                }
            }
            n += objs.size();
        }
        return n;
    }

    private int replayBgScale() {
        int n = 0;
        for (BgHook h : bgHooks) {
            Method m = h.scaleSet;
            if (m == null) continue;
            List<Object> objs = new ArrayList<>();
            List<Float> vals = new ArrayList<>();
            synchronized (h.scaleLast) {
                for (Map.Entry<Object, Float> e : h.scaleLast.entrySet()) {
                    Object obj = e.getKey();
                    Float val = e.getValue();
                    if (obj != null && val != null) {
                        objs.add(obj);
                        vals.add(val);
                    }
                }
            }
            for (int i = 0; i < objs.size(); i++) {
                try {
                    m.invoke(objs.get(i), vals.get(i));
                } catch (Throwable ex) {
                    Log.w(TAG, "system glass bg scale reapply failed", ex);
                }
            }
            n += objs.size();
        }
        return n;
    }

    private int hookCustomized(Class<?> vi) {
        int count = 0;
        for (Method x : vi.getDeclaredMethods()) {
            if (!x.getName().equals("setMaterialCustomized")) continue;
            final int n = x.getParameterCount();
            if (n != 10 && n != 13 && n != 14) continue;
            Class<?>[] ps = x.getParameterTypes();
            final int fin = n == 10 ? 8 : 11;
            final int[] ops = n == 10 ? new int[]{3, 6} : new int[]{3, 6, 9};
            if (ps[0] != float.class || ps[1] != float.class || ps[fin] != float.class) continue;
            boolean opsOk = true;
            for (int idx : ops) if (ps[idx] != float.class) { opsOk = false; break; }
            if (!opsOk) continue;
            final Method mx = x;
            mx.setAccessible(true);
            module.hook(x).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                int depth = C_DEPTH.get();
                if (depth > 0) return chain.proceed(); // 外层已处理，重载内部转调不再缩放
                C_DEPTH.set(1);
                try {
                    int pos = 0;
                    if (n == 14 && chain.getArg(13) instanceof Integer) pos = (Integer) chain.getArg(13);
                    Object self = chain.getThisObject();
                    int cat = category(self);
                    if (cat == CAT_VOLUME) return skipping(chain);
                    int style = styleOf(self, pos);
                    if (style < 0) style = lastStyle(self, pos);
                    boolean glass = style >= GLASS_MIN && style <= GLASS_MAX;
                    if (!glass && style != 0) return chain.proceed();
                    recordCustom(self, pos, mx, chain.getArgs().toArray());
                    if (skip(cat)) return skipping(chain);
                    if (!on) return chain.proceed();
                    float kt = glass ? tint : zTint, kb = glass ? blur : zBlur;
                    if (kt == 1f && kb == 1f && sat == 1f && alpha == 1f) return chain.proceed();
                    Object[] a = chain.getArgs().toArray();
                    a[0] = (Float) a[0] * kb;
                    a[1] = (Float) a[1] * sat;
                    for (int i : ops) a[i] = Math.min(1f, (Float) a[i] * kt);
                    a[fin] = Math.min(1f, (Float) a[fin] * alpha);
                    return chain.proceed(a);
                } finally {
                    C_DEPTH.set(depth);
                }
            });
            count++;
        }
        return count;
    }

    /** setMaterial 的汇合点：只记录（用于 style 兜底和实时重放），不改参数；兼容 2 参与 3 参重载。 */
    private void hookForce(Class<?> vi) throws Throwable {
        Method force2 = findMethod(vi, "setMaterialForce", int.class, int.class);
        Method force3 = findMethod(vi, "setMaterialForce", int.class, int.class, int.class);
        mForce = force3 != null ? force3 : force2;
        if (force2 != null) hookForceMethod(force2, 2);
        if (force3 != null) hookForceMethod(force3, 3);
    }

    private void hookForceMethod(Method force, int arity) throws Throwable {
        force.setAccessible(true);
        module.hook(force).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            if (NcTextGlass.applyingBlur() != null) return chain.proceed();
            Object[] args = chain.getArgs().toArray();
            Object me = chain.getThisObject();
            int cat = category(me);
            int pos = arity == 3 && args.length > 2 && args[2] instanceof Integer
                    ? (Integer) args[2] : 0;
            if (cat == CAT_VOLUME) {
                Object r0 = skipping(chain);
                clearRec(me, pos);
                return r0;
            }
            Object r = skip(cat) ? skipping(chain) : chain.proceed();
            if (args.length >= 2 && args[0] instanceof Integer && args[1] instanceof Integer
                    && (arity == 2 || args[2] instanceof Integer)) {
                int style = (Integer) args[0];
                Object self = chain.getThisObject();
                if (Boolean.TRUE.equals(r) && (style == 0 || (style >= GLASS_MIN && style <= GLASS_MAX)))
                    recordForce(self, pos, args, style, force);
                else
                    clearRec(self, pos);
            }
            return r;
        });
    }

    private boolean skip(int cat) {
        return cat == CAT_VOLUME || (cat == CAT_OTHER && exclOther);
    }

    /**
     * 材质所在窗口的分类，挂到窗口后缓存。还没挂到窗口时无法判断：返回 CAT_UNKNOWN（按普通处理），
     * 并在挂上窗口时重新判定，需要排除就用记录的原始参数重放一次，撤销已经套上的倍数。
     */
    private int category(Object impl) {
        synchronized (cats) {
            Integer c = cats.get(impl);
            if (c != null) return c;
        }
        try {
            Object vv = fView == null ? null : fView.get(impl);
            if (!(vv instanceof View)) return CAT_NORMAL;
            if (SbCapsule.owns(vv)) return CAT_VOLUME; // 状态栏胶囊：参数完全独立，不套用倍数
            View v = (View) vv;
            if (!v.isAttachedToWindow()) {
                watchAttach(impl, v);
                return CAT_UNKNOWN;
            }
            ViewGroup.LayoutParams lp = v.getRootView().getLayoutParams();
            if (!(lp instanceof WindowManager.LayoutParams)) return CAT_UNKNOWN;
            WindowManager.LayoutParams w = (WindowManager.LayoutParams) lp;
            int cat = w.type == TYPE_VOLUME_OVERLAY ? CAT_VOLUME
                    : w.type == TYPE_NOTIFICATION_SHADE || w.type == TYPE_STATUS_BAR ? CAT_NORMAL : CAT_OTHER;
            synchronized (cats) {
                cats.put(impl, cat);
            }
            if (cat == CAT_VOLUME) {
                synchronized (recs) {
                    recs.remove(impl);
                }
            }
            if (cat != CAT_NORMAL) {
                String title = String.valueOf(w.getTitle()).replaceAll(" of Task=\\d+", "");
                if (loggedExcl.add(cat + "|" + w.type + "|" + title))
                    Log.i(TAG, "system glass " + (cat == CAT_VOLUME ? "skip volume panel" : "other window")
                            + ": type=" + w.type + " title=" + title + " view=" + v.getClass().getName());
            }
            return cat;
        } catch (Throwable t) {
            return CAT_NORMAL;
        }
    }

    private void watchAttach(Object impl, View v) {
        synchronized (attachWatch) {
            if (attachWatch.put(v, Boolean.TRUE) != null) return;
        }
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View x) {
                x.removeOnAttachStateChangeListener(this);
                synchronized (attachWatch) {
                    attachWatch.remove(x);
                }
                Rec snap;
                synchronized (recs) {
                    snap = copy(recs.get(impl)); // 先取快照：判定为音量面板时会清掉记录
                }
                if (snap != null && skip(category(impl))) x.post(() -> replay(impl, x, snap));
            }

            @Override
            public void onViewDetachedFromWindow(View x) {
            }
        });
    }

    /** 复制一份记录；没有任何可重放的调用时返回 null。调用方持有 recs 锁。 */
    private static Rec copy(Rec src) {
        if (src == null) return null;
        Rec cp = new Rec();
        boolean any = false;
        for (int p = 0; p < MAX_POS; p++) {
            cp.style[p] = src.style[p];
            cp.force[p] = src.force[p];
            cp.fm[p] = src.fm[p];
            cp.cm[p] = src.cm[p];
            cp.cargs[p] = src.cargs[p];
            any |= src.force[p] != null || src.cargs[p] != null;
        }
        return any ? cp : null;
    }

    private static Object skipping(io.github.libxposed.api.XposedInterface.Chain chain) throws Throwable {
        boolean prev = SKIP.get();
        SKIP.set(true);
        try {
            return chain.proceed();
        } finally {
            SKIP.set(prev);
        }
    }

    private int styleOf(Object impl, int pos) {
        try {
            int ct = -1;
            Object arr = fContentType == null ? null : fContentType.get(impl);
            if (arr instanceof int[] && pos >= 0 && pos < ((int[]) arr).length) ct = ((int[]) arr)[pos];
            Field f;
            if (ct == 0) f = fSfGeo;
            else f = pos >= 0 && pos < posGeo.length ? posGeo[pos] : null;
            Object g = f == null ? null : f.get(impl);
            return g == null || fStyle == null ? -1 : fStyle.getInt(g);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 按「原值 × 当前倍数」写回；解析器没重写的字段（仍是上次写出值）从记住的原值重新计算。 */
    private void scale(Object g) {
        synchronized (geoStates) {
            GeoState st = geoStates.get(g);
            boolean fresh = st == null;
            if (fresh) st = new GeoState(geo.length);
            for (int i = 0; i < geo.length; i++) {
                Field f = geo[i];
                if (f == null) continue;
                try {
                    float now = f.getFloat(g);
                    float orig = !fresh && Float.compare(now, st.out[i]) == 0 ? st.orig[i] : now;
                    float v = orig * factor(i);
                    if ((i >= 2 && i <= 5) || i == 8) v = Math.min(1f, v); // 不透明度 / 高光强度上限 1
                    if (Float.compare(v, now) != 0) f.setFloat(g, v);
                    st.orig[i] = orig;
                    st.out[i] = v;
                } catch (Throwable ignored) {
                }
            }
            if (fresh) geoStates.put(g, st);
        }
    }

    /** 排除窗口重放时，若解析器未重写某些先前已被缩放过的字段，从记住的原值还原。 */
    private void restore(Object g) {
        synchronized (geoStates) {
            GeoState st = geoStates.remove(g);
            if (st == null) return;
            for (int i = 0; i < geo.length; i++) {
                Field f = geo[i];
                if (f == null) continue;
                try {
                    float now = f.getFloat(g);
                    if (Float.compare(now, st.out[i]) == 0 && Float.compare(st.orig[i], now) != 0) {
                        f.setFloat(g, st.orig[i]);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private float factor(int i) {
        if (!on) return 1f;
        switch (i) {
            case 0: return blur;
            case 1: return sat;
            case 2: case 3: case 4: return tint;
            case 5: return alpha;
            case 6: return refr;
            case 7: return refrR;
            case 8: return light;
            case 9: return lightW;
            default: return 1f;
        }
    }

    // ---------------- 记录与实时重放 ----------------

    private Rec rec(Object impl) {
        Rec r = recs.get(impl);
        if (r == null) recs.put(impl, r = new Rec());
        return r;
    }

    private void recordForce(Object impl, int pos, Object[] args, int style, Method method) {
        if (pos < 0 || pos >= MAX_POS) return;
        synchronized (recs) {
            Rec r = rec(impl);
            r.style[pos] = style;
            r.force[pos] = args;
            r.fm[pos] = method;
            r.cm[pos] = null; // 新预设：之前的自定义参数作废
            r.cargs[pos] = null;
        }
    }

    private void recordCustom(Object impl, int pos, Method m, Object[] args) {
        if (pos < 0 || pos >= MAX_POS) return;
        synchronized (recs) {
            Rec r = rec(impl);
            r.cm[pos] = m;
            r.cargs[pos] = args;
        }
    }

    private void clearRec(Object impl, int pos) {
        if (pos < 0 || pos >= MAX_POS) return;
        synchronized (recs) {
            Rec r = recs.get(impl);
            if (r == null) return;
            r.style[pos] = -1;
            r.force[pos] = null;
            r.fm[pos] = null;
            r.cm[pos] = null;
            r.cargs[pos] = null;
        }
    }

    private int lastStyle(Object impl, int pos) {
        if (pos < 0 || pos >= MAX_POS) return -1;
        synchronized (recs) {
            Rec r = recs.get(impl);
            return r == null ? -1 : r.style[pos];
        }
    }

    /** 对所有已记录的材质重走一遍原始调用：经过上面的 Hook 后自然套用新倍数。 */
    private void replayAll() {
        List<Object> impls = new ArrayList<>();
        List<Rec> snaps = new ArrayList<>();
        synchronized (recs) {
            for (Map.Entry<Object, Rec> e : recs.entrySet()) {
                Object key = e.getKey();
                Rec cp = copy(e.getValue());
                if (key != null && cp != null) {
                    impls.add(key);
                    snaps.add(cp);
                }
            }
        }
        int n = 0;
        for (int i = 0; i < impls.size(); i++) {
            Object impl = impls.get(i);
            Rec r = snaps.get(i);
            Object vv;
            try {
                vv = fView == null ? null : fView.get(impl);
            } catch (Throwable t) {
                vv = null;
            }
            if (!(vv instanceof View)) continue;
            View v = (View) vv;
            v.post(() -> replay(impl, v, r));
            n++;
        }
        int bgCount = replayBg();
        Log.i(TAG, "system glass live reapply x" + n + ", bg x" + bgCount);
    }

    private void replay(Object impl, View v, Rec r) {
        for (int p = 0; p < MAX_POS; p++) {
            try {
                if (r.force[p] != null) {
                    Method mf = r.fm[p] != null ? r.fm[p] : mForce;
                    if (mf != null) mf.invoke(impl, r.force[p]);
                }
                if (r.cargs[p] != null && r.cm[p] != null) r.cm[p].invoke(impl, r.cargs[p]);
            } catch (Throwable t) {
                Log.w(TAG, "system glass reapply failed", t);
            }
        }
        v.invalidate();
    }

    private void load() {
        on = !"0".equals(Conf.get("persist.land.sysglass", "1").trim())
                && (!appGlassHost || !"0".equals(Conf.get("persist.land.sysglass_apps", "0").trim()));
        exclOther = !"0".equals(Conf.get("persist.land.sysglass_excl_other", "1").trim());
        tint = num("sysglass_tint", 3f);
        blur = num("sysglass_blur", 3f);
        sat = num("sysglass_sat", 3f);
        alpha = num("sysglass_alpha", 1f);
        refr = num("sysglass_refr", 3f);
        refrR = num("sysglass_refr_r", 3f);
        light = num("sysglass_light", 3f);
        lightW = num("sysglass_light_w", 3f);
        zTint = num("sysglass_zero_tint", 3f);
        zBlur = num("sysglass_zero_blur", 3f);
        bgBlur = Math.max(BG_BLUR_MIN, num("sysglass_bg_blur", 5f)); // 0 会让 SystemUI 崩溃，旧配置里的 0 也一并兜底
        bgNoScale = !"0".equals(Conf.get(PROP_BG_NO_SCALE, "1").trim());
    }

    private static float num(String key, float max) {
        try {
            float v = Float.parseFloat(Conf.get("persist.land." + key, "1").trim());
            return !Float.isFinite(v) ? 1f : Math.max(0f, Math.min(max, v));
        } catch (Throwable t) {
            return 1f;
        }
    }

    private static Field findField(Class<?> c, String name) {
        for (; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> c, String name, Class<?>... params) {
        for (; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }
}
