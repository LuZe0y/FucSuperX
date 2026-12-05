package io.github.luze0y.fucsuperx;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.Log;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import dalvik.system.BaseDexClassLoader;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam;

/**
 * 原子岛（SystemUI 插件 com.vivo.systemuiplugin 内的 DynamicCapsuleContainer）全程使用系统玻璃材质 409~412，跟随深浅色。
 *
 * 原子岛运行在 com.vivo.systemuiplugin:island 独立进程，插件 ClassLoader 就绪后安装以下 Hook：
 * 1. View.setMaterialCustomized（10 参）-> 对原子岛容器改为 View.setMaterial(style, ct)。
 * 2. ContainerAnimatorCommon.updateBlurAppearance(false) -> 原子岛可见时强制为 true，收起的小胶囊也走材质。
 * 3. ContainerAnimatorCommon.mPaint 换成 GlassPaint：材质生效时黑色底色/渐变改为透明。
 * 4. drawBounds 后：清除音乐卡片 #background_show 黑底、隐藏两层光效、充电 PAG 去黑底（AGSL unblack）、
 *    逐帧同步材质区域（应用收回原子岛的插值动画不走弹簧回调）、补救卡住的材质。
 *
 * 开关（LSPosed 远程偏好，模块界面修改即时生效）：
 *   persist.land.island_glass_on     原子岛总开关：1=启用（默认），0=全部 Hook 直通、原子岛恢复系统原版（切换时原子岛进程自动重启）
 *   persist.land.island_glass        strong|medium，默认 strong。浅色 409/410，深色 411/412
 *   persist.land.island_glass_trans  1=应用过渡动画期间也保持玻璃（默认），0=原版行为
 *   persist.land.island_glass_sync   1=逐帧同步材质区域（默认），0=关闭
 *   persist.land.island_glass_ct     材质 contentType 0~2，默认 2（3 为缓存背景，展开 / 收起会露出拉伸的旧画面，已移除，旧配置 3 按 2 处理）
 *   persist.land.island_glass_debug  1=输出 [diag] 诊断日志，默认 0
 */
public class ModuleEntry extends XposedModule {
    private static final String TAG = "IslandGlass";
    private static final String SYSUI = "com.android.systemui";
    private static final String PLUGIN_APK = "SystemUIPlugin";
    private static final String PLUGIN_PKG = "com.vivo.systemuiplugin";
    private static final String CONTAINER = "com.vivo.island.view.DynamicCapsuleContainer";
    private static final String ANIMATOR = "com.vivo.island.animation.ContainerAnimatorCommon";
    private static final String PROP_GLASS = "persist.land.island_glass";
    private static final String PROP_TRANS = "persist.land.island_glass_trans";
    private static final String PROP_SYNC = "persist.land.island_glass_sync";
    private static final String PROP_ON = "persist.land.island_glass_on";
    /** 原子岛总开关。关闭时所有原子岛 Hook 直接走原版（GlassPaint 同样读取）。 */
    static volatile boolean islandOn = readOn();
    /** 右侧时间开启时原子岛胶囊向摄像头左侧伸展（独立于原子岛液态玻璃总开关）。 */
    private volatile boolean leftShiftPref = readLeftShiftPref();
    private static volatile boolean DEBUG = "1".equals(sysProp("persist.land.island_glass_debug", "0").trim()); // onModuleLoaded 后按远程偏好刷新

    private String processName = "";
    private volatile boolean systemServer;
    private Method setMaterial;
    private volatile boolean configHooked;
    private final Map<View, Integer> applied = Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<ClassLoader> hookedLoaders = Collections.newSetFromMap(new WeakHashMap<>());

    // ContainerAnimatorCommon 反射缓存
    private Field fBlurVisible, fPaint, fMainCapsule, fSubCapsule, fCapSub;
    private Method mSysNeedBlur, mClearMaterial, mSetMaterialAlpha;
    private volatile Method mGetDisplayRect, mIsAppTransition;
    private volatile int glassGen;
    private SystemGlass systemGlass;
    private volatile ClassLoader systemUiLoader;

    static {
        Log.e(TAG, "class loaded");
    }

    public ModuleEntry() {
        Log.e(TAG, "constructed");
    }

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
        systemServer = param.isSystemServer()
                || "system".equals(processName)
                || "android".equals(processName)
                || "system_server".equals(processName);
        Log.e(TAG, "onModuleLoaded process=" + processName + " sys=" + systemServer + " api=" + safeApi());
        Conf.init(this, processName); // 远程偏好：模块界面无 root 修改配置
        IslandWhitelist.init();
        if (systemServer) return; // system_server 严格隔离：绝不初始化 SystemGlass 或任何 UI Hook
        IslandNotice.init();
        DEBUG = "1".equals(sysProp("persist.land.island_glass_debug", "0").trim());
        islandOn = readOn(); // 远程偏好就绪后重新读取
        leftShiftPref = readLeftShiftPref();
        Conf.subscribe(this::onConfChanged); // 配置实时生效
        if (SystemGlass.wants(processName)) {
            try {
                (systemGlass = new SystemGlass(this)).install(); // 系统液态玻璃调节（不含原子岛进程）
            } catch (Throwable t) {
                error("system glass install failed", t);
            }
        }
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        systemServer = true;
        Log.e(TAG, "onSystemServerStarting process=" + processName);
        Conf.init(this, processName); // 幂等：若 onModuleLoaded 时远程偏好尚未就绪则补连
        IslandWhitelist.init();
        try {
            IslandWhitelist.installSystemServer(this, param.getClassLoader());
        } catch (Throwable t) {
            error("island whitelist system_server install failed", t);
        }
    }

    @Override
    public void onPackageReady(io.github.libxposed.api.XposedModuleInterface.PackageReadyParam param) {
        if (systemServer) return;
        Log.e(TAG, "onPackageReady pkg=" + param.getPackageName() + " proc=" + processName + " first=" + param.isFirstPackage());
        if (PLUGIN_PKG.equals(param.getPackageName()) && param.isFirstPackage()) {
            ClassLoader pluginCl = param.getClassLoader();
            onPluginLoader(pluginCl); // 插件独立进程：直接用应用 ClassLoader 安装原子岛与白名单 Hook
            if (PLUGIN_PKG.equals(processName)) {
                try {
                    IslandWhitelist.installSettings(this, pluginCl); // 应用通知管理 → 显示实时活动开关
                } catch (Throwable t) {
                    error("island whitelist settings install failed", t);
                }
            }
        }
        if (SYSUI.equals(param.getPackageName()) && SYSUI.equals(processName) && param.isFirstPackage()) {
            systemUiLoader = param.getClassLoader();
            try {
                PanelBlurFps.install(this, systemUiLoader);
            } catch (Throwable t) {
                error("panel blur fps install failed", t);
            }
            if (systemGlass != null) {
                try {
                    systemGlass.installSysui(param.getClassLoader()); // 下拉面板背景模糊
                } catch (Throwable t) {
                    error("system glass bg blur install failed", t);
                }
            }
            try {
                new NcLand(this).install(param.getClassLoader()); // 横屏通知中心分栏
            } catch (Throwable t) {
                error("nc land install failed", t);
            }
            try {
                new NcTopBlur(this).install(param.getClassLoader()); // 通知中心上滑顶部模糊延长到大号时间下方
            } catch (Throwable t) {
                error("nc top blur install failed", t);
            }
            try {
                new NcSpacing(this).install(param.getClassLoader());
            } catch (Throwable t) {
                error("nc spacing install failed", t);
            }
            try {
                new NcBackground(this).install(param.getClassLoader());
            } catch (Throwable t) {
                error("nc background install failed", t);
            }
            try {
                new SbCapsule(this).install(param.getClassLoader()); // 状态栏网速 / 信号 / Wi-Fi / 电池合进玻璃胶囊
            } catch (Throwable t) {
                error("sb capsule install failed", t);
            }
            try {
                new SbSignalStack(this).install(param.getClassLoader()); // 原生状态栏双卡信号上下堆叠
            } catch (Throwable t) {
                error("sb signal stack install failed", t);
            }
        }
        if (UpdaterHook.PKG.equals(param.getPackageName()) && param.isFirstPackage()) {
            try {
                new UpdaterHook(this).install(param.getClassLoader(), param.getApplicationInfo(), processName); // 系统升级：禁止检查更新
            } catch (Throwable t) {
                error("updater hook install failed", t);
            }
        }
        if (SettingsHook.PKG.equals(param.getPackageName()) && param.isFirstPackage()) {
            try {
                new SettingsHook(this).install(param.getClassLoader()); // 设置首页顶部 FucSuperX 入口
            } catch (Throwable t) {
                error("settings entry install failed", t);
            }
        }
    }

    private String safeApi() {
        try { return String.valueOf(getApiVersion()); } catch (Throwable t) { return "?" + t; }
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        if (systemServer) return;
        Log.e(TAG, "onPackageLoaded pkg=" + param.getPackageName() + " first=" + param.isFirstPackage());
        if (!param.isFirstPackage()) return;
        String pkg = param.getPackageName();
        boolean sysui = SYSUI.equals(pkg) && SYSUI.equals(processName);
        boolean plugin = PLUGIN_PKG.equals(pkg) && processName != null && processName.startsWith(PLUGIN_PKG); // 原子岛实际运行在 com.vivo.systemuiplugin:island 独立进程
        if (!sysui && !plugin) return;
        if (sysui) systemUiLoader = param.getDefaultClassLoader();
        try {
            install();
            info("installed in " + processName + " (pkg=" + pkg + ")");
        } catch (Throwable t) {
            error("install failed, module inactive", t);
        }
    }

    // 409~412 的模糊半径 / 折射参数由 BlurMaterial.resolveGlassEffectBlurGeometryByStyle 填进 BlurGeometry。
    // setMaterialBlurRadius 对 style>=0 的材质无效（要求 style==-1），所以直接改解析结果。只在原子岛进程生效。
    private void installGeometryHook() {
        try {
            String proc = android.app.Application.getProcessName();
            if (proc == null || !proc.endsWith(":island")) return;
            Class<?> bm = Class.forName("android.view.blur.BlurMaterial");
            Method m = null;
            for (Method x : bm.getDeclaredMethods()) {
                if (x.getName().equals("resolveGlassEffectBlurGeometryByStyle")
                        && x.getParameterCount() == 2 && x.getParameterTypes()[1] == int.class) { m = x; break; }
            }
            if (m == null) { info("geometry resolver not found"); return; }
            Class<?> gc = m.getParameterTypes()[0];
            final Field fBlur = findField(gc, "mBlurRadius");
            final Field fRefr = findField(gc, "mRefractionIntensity");
            final Field fRefrR = findField(gc, "mRefractionRange");
            hook(m).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                Object r = chain.proceed();
                Object g = chain.getArg(0);
                Object s = chain.getArg(1);
                if (!islandOn || g == null || !(s instanceof Integer)) return r;
                int style = (Integer) s;
                if (style < 409 || style > 412) return r;
                try {
                    float blur = Math.max(0f, parseFloat("persist.land.island_glass_blur", 0f));
                    float ri = parseFloat("persist.land.island_glass_refr", -1f);
                    float rr = parseFloat("persist.land.island_glass_refr_r", -1f);
                    if (fBlur != null && blur >= 0) fBlur.setFloat(g, blur);
                    if (fRefr != null && ri >= 0) fRefr.setFloat(g, ri);
                    if (fRefrR != null && rr >= 0) fRefrR.setFloat(g, rr);
                    if (DEBUG) diag("geometry style=" + style
                            + " blur=" + (fBlur == null ? "?" : fBlur.getFloat(g))
                            + " refr=" + (fRefr == null ? "?" : fRefr.getFloat(g))
                            + " range=" + (fRefrR == null ? "?" : fRefrR.getFloat(g)));
                } catch (Throwable t) {
                    warn("geometry override failed", t);
                }
                return r;
            });
            info("geometry hook installed");
        } catch (Throwable t) {
            warn("geometry hook failed", t);
        }
    }

    private void install() throws Throwable {
        installGeometryHook();
        setMaterial = View.class.getMethod("setMaterial", int.class, int.class);
        Method customized = View.class.getMethod("setMaterialCustomized",
                float.class, float.class, int.class, float.class, int.class,
                int.class, float.class, int.class, float.class, int.class);

        final Class<?> ret = customized.getReturnType();
        info("View.setMaterialCustomized return=" + ret + ", setMaterial return=" + setMaterial.getReturnType());
        hook(customized).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
            Object self = chain.getThisObject();
            if (!islandOn || IN_RECIPE.get() || !(self instanceof View) || !isContainer(self.getClass())) return chain.proceed();
            View v = (View) self;
            ensureConfigHook(v.getClass());
            int style = styleFor(v.getResources().getConfiguration());
            info("intercept setMaterialCustomized(tint=" + Integer.toHexString((Integer) chain.getArg(2)) + ") -> setMaterial " + style);
            if (applyStyle(v, style)) return ret == boolean.class ? Boolean.TRUE : null;
            return chain.proceed(); // 不支持该 style 时回退原版自定义模糊
        });

        // 下拉控制中心等场景胶囊会缩成摄像头处的小圆点：原版此时是黑色（与挖孔融为一体），
        // 玻璃会在截图/录屏里露出一个小玻璃球。圆点状态下把材质区域置空，GlassPaint 同时恢复黑色。
        try {
            Method region = View.class.getMethod("setMaterialRegion", RectF.class, float.class);
            hook(region).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                Object self = chain.getThisObject();
                if (!islandOn || !(self instanceof View) || !isContainer(self.getClass())) return chain.proceed();
                Object a0 = chain.getArg(0);
                if (a0 instanceof RectF && isDot((RectF) a0)) {
                    if (DEBUG) diag("region dot -> empty " + ((RectF) a0).toShortString());
                    return chain.proceed(new Object[]{new RectF(), 0f});
                }
                return chain.proceed();
            });
            info("View.setMaterialRegion hooked");
        } catch (Throwable t) {
            warn("setMaterialRegion hook failed (camera dot may show glass in screenshots)", t);
        }

        // 插件 ClassLoader 创建后安装原子岛相关 Hook。
        // vivo 插件不一定走 PluginInstance 的 PathClassLoader(3 参)，也可能经 LoadedApk/ApplicationLoaders
        // 创建（libLockProcess.so 已映射即为此路径），因此 Hook BaseDexClassLoader 的全部构造器。
        int n = 0;
        for (Constructor<?> k : BaseDexClassLoader.class.getDeclaredConstructors()) {
            Class<?>[] ps = k.getParameterTypes();
            if (ps.length == 0 || ps[0] != String.class) continue;
            try {
                hook(k).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                    Object r = chain.proceed();
                    Object dex = chain.getArg(0);
                    if (dex instanceof String && isPluginDex((String) dex)) {
                        info("plugin loader created: " + dex);
                        onPluginLoader((ClassLoader) chain.getThisObject());
                    }
                    return r;
                });
                n++;
            } catch (Throwable t) {
                warn("hook " + k + " failed", t);
            }
        }
        info("BaseDexClassLoader ctor hooks: " + n);
    }

    /** 内置版在 /system/priv-app/SystemUIPlugin/，应用商店更新后在 /data/app/…/com.vivo.systemuiplugin-…/，两种都要认。 */
    private static boolean isPluginDex(String dex) {
        return dex.contains(PLUGIN_APK) || dex.contains(PLUGIN_PKG + "-") || dex.contains("/" + PLUGIN_PKG + "/");
    }

    private synchronized void onPluginLoader(ClassLoader cl) {
        if (!hookedLoaders.add(cl)) return;
        try {
            IslandWhitelist.installPlugin(this, cl); // 实况通知白名单（SystemUI 分发 & :island 大卡片）
        } catch (Throwable t) {
            error("island whitelist plugin install failed", t);
        }
        if (SYSUI.equals(processName)) {
            try {
                IslandNotice.installSysuiPlugin(this, cl); // 普通通知上原子岛（监听通知 & 抑制原生横幅）
            } catch (Throwable t) {
                error("island notice sysui install failed", t);
            }
            try {
                new NcHeader(this, systemUiLoader).install(cl); // 通知中心时间 / 日期大号居中
            } catch (Throwable t) {
                error("nc header install failed", t);
            }
        } else if (processName != null && processName.endsWith(":island")) {
            try {
                IslandNotice.installIsland(this, cl); // 普通通知原子岛大卡展开渲染
            } catch (Throwable t) {
                error("island notice island install failed", t);
            }
            try {
                installLeftShiftHooks(cl); // 右侧时间开启时原子岛胶囊向摄像头左侧伸展
            } catch (Throwable t) {
                error("island left-shift install failed", t);
            }
        }
        try {
            Class<?> cac = Class.forName(ANIMATOR, false, cl);
            fBlurVisible = findField(cac, "mBlurVisible");
            fPaint = findField(cac, "mPaint");
            fMainCapsule = findField(cac, "mMainCapsule");
            fSubCapsule = findField(cac, "mSubCapsule");
            fCapSub = findField(cac, "mCapContentSub");
            fContainer = findField(cac, "mContainer");
            mSysNeedBlur = findMethod(cac, "isSystemNeedEnableBlur");
            mClearMaterial = findMethod(View.class, "clearMaterial");
            mSetMaterialAlpha = findMethod(View.class, "setMaterialAlpha", float.class);
            if (fBlurVisible == null || fPaint == null || fMainCapsule == null) {
                warn("ContainerAnimatorCommon fields missing, capsule glass disabled", null);
                return;
            }

            for (Constructor<?> k : cac.getDeclaredConstructors()) {
                hook(k).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        wrapPaint(chain.getThisObject());
                        registerLeftShiftContainer(chain.getThisObject());
                    } catch (Throwable t) {
                        warn("wrap paint failed", t);
                    }
                    return r;
                });
            }

            Method uba = cac.getDeclaredMethod("updateBlurAppearance", boolean.class);
            uba.setAccessible(true);
            mUpdateBlur = uba;
            fSmallLight = findField(cac, "smallEffectLightView");
            fBigLight = findField(cac, "bigEffectLightView");
            fStroke = findField(cac, "mStrokePaint");
            hook(uba).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                Object anim = chain.getThisObject();
                Object want = chain.getArg(0);
                boolean force = islandOn && Boolean.FALSE.equals(want) && shouldForce(anim);
                if (DEBUG) diag("updateBlurAppearance(" + want + ") force=" + force + " why=" + forceWhy);
                return force ? chain.proceed(new Object[]{Boolean.TRUE}) : chain.proceed();
            });

            installFxHook();

            Method db = cac.getDeclaredMethod("drawBounds", android.graphics.Canvas.class);
            hook(db).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                Object anim = chain.getThisObject();
                syncLeftShiftDuringAppAnim(anim);
                if (!islandOn) return chain.proceed();
                updateDot(anim); // 先于原版绘制判定，让本帧 GlassPaint 就画对颜色
                reportIslandCenter(anim); // 状态栏胶囊的玻璃竖直中心对齐原子岛
                updateStroke(anim);
                syncRegion(anim);           // 材质区域跟随胶囊：放在绘制前，与本帧胶囊形状同帧提交，避免玻璃落后一帧
                Object r = chain.proceed();
                fixOpaqueBackgrounds(anim); // 音乐卡片 #background_show 黑底
                fixEffectLights(anim);      // 材质可见时隐藏两层光效
                fixLumaKey(anim);           // 充电 PAG 去黑底
                reviveStuckBlur(anim);
                updateTextInvert(anim);     // 小胶囊文字随背景亮度反色
                return r;
            });

            try {
                Class<?> cfg = Class.forName("com.vivo.island.animation.IslandAnimConfigsCommon", false, cl);
                info("flags SUPPORT_REAL_TIME_BLUR=" + cfg.getField("SUPPORT_REAL_TIME_BLUR").get(null)
                        + " DEBUG_ENABLE_ISLAND_BLUR=" + cfg.getField("DEBUG_ENABLE_ISLAND_BLUR").get(null));
            } catch (Throwable t) {
                warn("read island flags failed", t);
            }
            info("plugin hooks installed (" + cl + ")");
        } catch (Throwable t) {
            warn("plugin hook failed, capsule glass disabled", t);
        }
    }

    // ===== 小胶囊文字随背景亮度反色 =====
    // 用 SurfaceFlinger 的 CompositionSamplingListener 采样胶囊背后（本窗口以下图层）的中位亮度，
    // 背景偏亮时给胶囊内的 TextView 挂一层反色 ColorMatrix（硬件层 paint），偏暗时还原。
    // 作用于小胶囊与展开岛（玻璃可见、非圆点）；音乐展开岛额外反色播放控制按钮（iv_menu_item）和进度条，
    // 专辑封面等其他图片不处理。
    //   persist.land.island_glass_invert     1 开 / 0 关，默认 1
    //   persist.land.island_glass_invert_hi  亮度高于此值切成反色，默认 0.6
    //   persist.land.island_glass_invert_lo  亮度低于此值恢复，默认 0.5（两值之间保持不变，防抖）
    private static final String PROP_INVERT = "persist.land.island_glass_invert";
    private static final float SMALL_MAX_H = 140f;
    private android.view.CompositionSamplingListener sampler;
    private View samplerHost;
    private final View.OnAttachStateChangeListener samplerDetach = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View v) {}
        @Override public void onViewDetachedFromWindow(View v) {
            if (v == samplerHost) stopSampler();
        }
    };
    private final int[] sampleLoc = new int[2];
    private final android.graphics.Rect wantRect = new android.graphics.Rect();
    private final android.graphics.Rect sampleRect = new android.graphics.Rect();
    private volatile Method mGetSurfaceControl;
    private long lastSampleReg, lastTextScan;
    private volatile boolean lightBg;
    private boolean invertBroken;
    private float invHi = 0.6f, invLo = 0.5f;
    private android.graphics.Paint invertPaint;
    private final java.util.WeakHashMap<View, Integer> inverted = new java.util.WeakHashMap<>();

    private void updateTextInvert(Object anim) {
        if (invertBroken) return;
        try {
            View c = fContainer == null ? null : (View) fContainer.get(anim);
            if (c == null) return;
            boolean on = !"0".equals(sysProp(PROP_INVERT, "1").trim());
            RectF r = null;
            if (on && c.isAttachedToWindow() && fBlurVisible.getBoolean(anim) && !GlassPaint.dot) {
                Object cap = fMainCapsule.get(anim);
                if (cap != null) {
                    ensureCapsuleMethods(cap);
                    r = (RectF) mGetDisplayRect.invoke(cap);
                }
            }
            if (r == null || r.isEmpty()) {
                stopSampler();
                applyInvert(c, false);
                return;
            }
            ensureSampler(c, r);
            applyInvert(c, lightBg);
        } catch (Throwable t) {
            invertBroken = true;
            stopSampler();
            warn("text invert disabled", t);
        }
    }

    private void ensureSampler(View c, RectF r) throws Throwable {
        c.getLocationOnScreen(sampleLoc);
        wantRect.set(
                sampleLoc[0] + Math.round(r.left), sampleLoc[1] + Math.round(r.top),
                sampleLoc[0] + Math.round(r.right), sampleLoc[1] + Math.round(r.bottom));
        if (wantRect.width() <= 0 || wantRect.height() <= 0) return;
        if (sampler != null && samplerHost == c
                && Math.abs(wantRect.left - sampleRect.left) <= 8 && Math.abs(wantRect.right - sampleRect.right) <= 8
                && Math.abs(wantRect.top - sampleRect.top) <= 8 && Math.abs(wantRect.bottom - sampleRect.bottom) <= 8) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (samplerHost != null && now - lastSampleReg < 200) return;
        Object root = c.getRootSurfaceControl();
        if (root == null || c.getDisplay() == null) return;
        Method getSc = mGetSurfaceControl;
        if (getSc == null || !getSc.getDeclaringClass().isInstance(root)) {
            getSc = mGetSurfaceControl = root.getClass().getMethod("getSurfaceControl");
        }
        android.view.SurfaceControl sc = (android.view.SurfaceControl) getSc.invoke(root);
        if (sc == null || !sc.isValid()) return;
        invHi = parseFloat("persist.land.island_glass_invert_hi", 0.6f);
        invLo = parseFloat("persist.land.island_glass_invert_lo", 0.5f);
        if (sampler == null) {
            sampler = new android.view.CompositionSamplingListener(c.getContext().getMainExecutor()) {
                @Override
                public void onSampleCollected(float luma) {
                    onLuma(luma);
                }
            };
        } else if (samplerHost != null) {
            android.view.CompositionSamplingListener.unregister(sampler);
        }
        if (samplerHost != c) {
            if (samplerHost != null) samplerHost.removeOnAttachStateChangeListener(samplerDetach);
            c.addOnAttachStateChangeListener(samplerDetach);
        }
        android.view.CompositionSamplingListener.register(sampler, c.getDisplay().getDisplayId(), sc, new android.graphics.Rect(wantRect));
        sampleRect.set(wantRect);
        samplerHost = c;
        lastSampleReg = now;
        if (DEBUG) diag("sampler -> " + wantRect.toShortString());
    }

    private void onLuma(float l) {
        View h = samplerHost;
        if (h == null) return;
        boolean nl = lightBg ? l > invLo : l > invHi;
        if (DEBUG) diag("luma=" + l + " light=" + nl);
        if (nl == lightBg) return;
        lightBg = nl;
        h.postInvalidateOnAnimation();
    }

    private void stopSampler() {
        View prev = samplerHost;
        if (sampler != null && prev != null) {
            try {
                android.view.CompositionSamplingListener.unregister(sampler);
            } catch (Throwable ignored) {
            }
        }
        if (prev != null) prev.removeOnAttachStateChangeListener(samplerDetach);
        samplerHost = null;
        sampleRect.setEmpty();
        lightBg = false;
    }

    private void applyInvert(View c, boolean on) {
        if (!on) {
            if (inverted.isEmpty()) return;
            for (Map.Entry<View, Integer> e : inverted.entrySet()) {
                if (e.getKey() != null) e.getKey().setLayerType(e.getValue(), null);
            }
            inverted.clear();
            if (DEBUG) diag("text invert off");
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastTextScan < 250 && !inverted.isEmpty()) return;
        lastTextScan = now;
        if (invertPaint == null) {
            invertPaint = new android.graphics.Paint();
            invertPaint.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[]{
                    -1, 0, 0, 0, 255,
                    0, -1, 0, 0, 255,
                    0, 0, -1, 0, 255,
                    0, 0, 0, 1, 0}));
        }
        int before = inverted.size();
        scanText(c, 0);
        if (DEBUG && inverted.size() != before) diag("text invert on, views=" + inverted.size());
    }

    private final java.util.Map<Integer, String> idNames = new java.util.HashMap<>();

    private String idName(View v) {
        int id = v.getId();
        if (id == View.NO_ID) return "";
        String n = idNames.get(id);
        if (n == null) {
            try {
                n = v.getResources().getResourceEntryName(id);
            } catch (Throwable t) {
                n = "";
            }
            idNames.put(id, n);
        }
        return n;
    }

    /** 进度条：RemoteViews 里可能是自定义类，只看无障碍类名。 */
    private static boolean isProgress(View v) {
        if (v instanceof android.widget.ProgressBar) return true;
        CharSequence cn = v.getAccessibilityClassName();
        return cn != null && (cn.toString().endsWith("SeekBar") || cn.toString().endsWith("ProgressBar"));
    }

    private void scanText(View v, int d) {
        if (d > 16 || v.getVisibility() != View.VISIBLE) return;
        String name = idName(v);
        if ("menu_media".equals(name) || "album_view".equals(name)) return; // 应用图标、专辑封面保持原色
        if (v instanceof android.widget.TextView || isProgress(v)
                || (v instanceof android.widget.ImageView && "iv_menu_item".equals(name))) {
            if (!inverted.containsKey(v)) {
                inverted.put(v, v.getLayerType());
                v.setLayerType(View.LAYER_TYPE_HARDWARE, invertPaint);
            }
            return;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) scanText(g.getChildAt(i), d + 1);
        }
    }

    private volatile Method mGetDisplayRadius, mSetRegion;
    private final RectF lastRegion = new RectF();
    private float lastRadius = -1f;
    private View subGlassView;
    private int subGlassStyle = Integer.MIN_VALUE;
    private int subGlassGen = -1;
    private final RectF lastSubRegion = new RectF();
    private float lastSubRadius = -1f;
    private float lastSubAlpha = -1f;

    private void ensureCapsuleMethods(Object cap) throws NoSuchMethodException {
        if (mGetDisplayRect == null) {
            mGetDisplayRect = cap.getClass().getMethod("getDisplayRect");
        }
        if (mIsAppTransition == null) {
            mIsAppTransition = findMethod(cap.getClass(), "isAppTransitionRunning");
        }
    }

    /**
     * 应用收回原子岛（单胶囊）时，胶囊形状由 CapsuleInterpolatorAnimator 逐帧 setProp 驱动，
     * 不走弹簧回调，原版不会每帧 setMaterialRegion -> 玻璃区域停在旧值，表现为"透明胶囊先出现、玻璃后到"。
     * 这里在每次绘制时比对实际显示区域，变化了就直接同步给材质；双胶囊（state == 3）时同步副胶囊
     * mCapContentSub 的独立液态玻璃材质。persist.land.island_glass_sync=0 可关闭主胶囊逐帧同步。
     */
    private void syncRegion(Object anim) {
        try {
            if (!fBlurVisible.getBoolean(anim)) {
                lastRadius = -1f;
                clearSubGlass();
                return;
            }
            Object cap = fMainCapsule.get(anim);
            Object c = fContainer == null ? null : fContainer.get(anim);
            if (cap == null || !(c instanceof View)) {
                clearSubGlass();
                return;
            }
            ensureCapsuleMethods(cap);
            if (mGetDisplayRadius == null) mGetDisplayRadius = cap.getClass().getMethod("getDisplayRadius");
            if (mSetRegion == null) mSetRegion = View.class.getMethod("setMaterialRegion", RectF.class, float.class);
            RectF r = (RectF) mGetDisplayRect.invoke(cap);
            float rad = (Float) mGetDisplayRadius.invoke(cap);
            if (r != null && r.width() >= 2f && r.height() >= 2f
                    && "1".equals(sysProp(PROP_SYNC, "1").trim())
                    && (!r.equals(lastRegion) || rad != lastRadius)) {
                lastRegion.set(r);
                lastRadius = rad;
                mSetRegion.invoke(c, new RectF(r), rad);
                if (DEBUG) diag("syncRegion " + r.toShortString() + " r=" + rad
                        + " trans=" + (mIsAppTransition == null ? "?" : mIsAppTransition.invoke(cap)));
            }
            syncSubRegion(anim, (View) c, r);
        } catch (Throwable t) {
            Log.w(TAG, "syncRegion failed", t);
        }
    }

    /** 双胶囊态下副胶囊 mCapContentSub 与主胶囊分离，单独挂载同样式液态玻璃并随显隐清理。 */
    private void syncSubRegion(Object anim, View container, RectF mainRect) {
        try {
            if (fSubCapsule == null || fCapSub == null || !islandOn || GlassPaint.dot) {
                clearSubGlass();
                return;
            }
            Object subCap = fSubCapsule.get(anim);
            Object subObj = fCapSub.get(anim);
            if (subCap == null || !(subObj instanceof View)) {
                clearSubGlass();
                return;
            }
            View subView = (View) subObj;
            if (subView.getVisibility() != View.VISIBLE || subView.getWidth() < 2 || subView.getHeight() < 2) {
                clearSubGlass();
                return;
            }
            float alpha = subView.getAlpha();
            if (alpha < 0.02f) {
                clearSubGlass();
                return;
            }
            ensureCapsuleMethods(subCap);
            RectF subRect = (RectF) mGetDisplayRect.invoke(subCap);
            if (subRect == null || subRect.width() < 2f || subRect.height() < 2f) {
                clearSubGlass();
                return;
            }
            boolean exposed = mainRect == null
                    || subRect.left < mainRect.left - 2f
                    || subRect.right > mainRect.right + 2f;
            if (!exposed) {
                clearSubGlass();
                return;
            }
            int style = styleFor(container.getResources().getConfiguration());
            int gen = glassGen;
            if (subGlassView != subView) {
                clearSubGlass();
            }
            if (subGlassView != subView || subGlassStyle != style || subGlassGen != gen) {
                subView.setWillNotDraw(false);
                if (!applySubStyle(subView, style)) {
                    clearSubGlass();
                    return;
                }
                subGlassView = subView;
                subGlassStyle = style;
                subGlassGen = gen;
                lastSubRadius = -1f;
                lastSubAlpha = -1f;
            }
            float w = subView.getWidth();
            float h = subView.getHeight();
            float rad = Math.min(w, h) / 2f;
            if (lastSubRegion.left != 0f || lastSubRegion.top != 0f || lastSubRegion.right != w
                    || lastSubRegion.bottom != h || lastSubRadius != rad) {
                lastSubRegion.set(0f, 0f, w, h);
                lastSubRadius = rad;
                mSetRegion.invoke(subView, new RectF(0f, 0f, w, h), rad);
                if (DEBUG) diag("syncSubRegion " + subRect.toShortString() + " r=" + rad);
            }
            if (mSetMaterialAlpha != null && Math.abs(alpha - lastSubAlpha) > 0.02f) {
                lastSubAlpha = alpha;
                mSetMaterialAlpha.invoke(subView, alpha);
            }
        } catch (Throwable t) {
            Log.w(TAG, "syncSubRegion failed", t);
        }
    }

    private void clearSubGlass() {
        View v = subGlassView;
        subGlassView = null;
        subGlassStyle = Integer.MIN_VALUE;
        subGlassGen = -1;
        lastSubRadius = -1f;
        lastSubAlpha = -1f;
        lastSubRegion.setEmpty();
        if (v != null && mClearMaterial != null) {
            try {
                mClearMaterial.invoke(v);
            } catch (Throwable ignored) {
            }
        }
    }

    private boolean applySubStyle(View v, int style) {
        try {
            Object ok = setMaterial.invoke(v, style, contentType());
            if (Boolean.TRUE.equals(ok)) {
                applyFps(v);
                if (style == STYLE_FOLDER) applyFolderRecipe(v);
                else tuneEdgeLight(v);
                return true;
            }
        } catch (Throwable t) {
            warn("sub setMaterial(" + style + ") failed", t);
        }
        return false;
    }

    private final int[] islLoc = new int[2];

    /** 收起的小胶囊 / 圆点的竖直中心（屏幕坐标）交给状态栏胶囊；展开的大岛不算。 */
    private void reportIslandCenter(Object anim) {
        try {
            if (mGetDisplayRect == null || fContainer == null) return;
            Object cap = fMainCapsule.get(anim);
            View c = (View) fContainer.get(anim);
            if (cap == null || c == null) return;
            RectF r = (RectF) mGetDisplayRect.invoke(cap);
            if (r == null || r.height() < 40f || r.height() > SMALL_MAX_H) return;
            c.getLocationOnScreen(islLoc);
            SbCapsule.reportIsland(islLoc[1] + r.centerY());
        } catch (Throwable ignored) {
        }
    }

    private void wrapPaint(Object anim) throws IllegalAccessException {
        Object p = fPaint.get(anim);
        if (p instanceof GlassPaint || !(p instanceof Paint)) return;
        fPaint.set(anim, new GlassPaint((Paint) p, anim, fBlurVisible));
    }

    // 原版在胶囊外沿画一圈 #26FFFFFF 描边（为黑底设计）。叠在玻璃上时这圈白线不随背景变化，深色下上下直边尤其明显。
    // 玻璃可见时改用 persist.land.island_glass_stroke 指定的颜色（默认 0=不画，可设如 0x14FFFFFF），其余时候还原。
    private static final int STROKE_ORIG = 0x26FFFFFF;
    private Field fStroke;

    private void updateStroke(Object anim) {
        try {
            if (fStroke == null) return;
            Object p = fStroke.get(anim);
            if (!(p instanceof Paint)) return;
            boolean glass = fBlurVisible.getBoolean(anim) && !GlassPaint.dot;
            int want = glass ? strokeColor() : STROKE_ORIG;
            if (((Paint) p).getColor() != want) {
                ((Paint) p).setColor(want);
                if (DEBUG) diag("stroke -> #" + Integer.toHexString(want));
            }
        } catch (Throwable t) {
            Log.w(TAG, "updateStroke failed", t);
        }
    }

    private static int strokeColor() {
        try {
            return (int) Long.decode(sysProp("persist.land.island_glass_stroke", "0").trim()).longValue();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 胶囊缩成摄像头挖孔处的小圆点（近似正圆且比收起的小胶囊矮）。收起的小胶囊高 112，圆点约 75x75。 */
    private static boolean isDot(RectF r) {
        if (r == null || r.isEmpty()) return false;
        return r.height() < 104f && r.width() <= r.height() * 1.2f;
    }

    private void updateDot(Object anim) {
        try {
            Object cap = fMainCapsule.get(anim);
            if (cap == null) return;
            ensureCapsuleMethods(cap);
            boolean d = isDot((RectF) mGetDisplayRect.invoke(cap));
            if (d != GlassPaint.dot) {
                GlassPaint.dot = d;
                Object p = fPaint.get(anim);
                if (p instanceof Paint && !d && fBlurVisible.getBoolean(anim)) {
                    ((Paint) p).setColor(0); // 离开圆点立即恢复透明
                    ((Paint) p).setShader(null);
                }
                if (DEBUG) diag("dot=" + d);
            }
        } catch (Throwable t) {
            Log.w(TAG, "updateDot failed", t);
        }
    }

    /** 原子岛可见、不在应用过渡动画、系统允许实时模糊时，强制启用材质（含收起的小胶囊）。 */
    private boolean shouldForce(Object anim) {
        try {
            Object cap = fMainCapsule.get(anim);
            if (cap == null) return false;
            ensureCapsuleMethods(cap);
            RectF r = (RectF) mGetDisplayRect.invoke(cap);
            if (r == null || r.width() < 2f || r.height() < 2f) { forceWhy = "rect=" + r; return false; }
            // 原版在"应用收回到原子岛"的弹簧动画期间（约 1s，onSpringEnded 才清标志）不开材质，表现为首次出现延迟。
            // 默认忽略该标志、动画期间也保持玻璃；persist.land.island_glass_trans=0 可恢复原版行为。
            if (!"1".equals(sysProp(PROP_TRANS, "1").trim())
                    && mIsAppTransition != null && Boolean.TRUE.equals(mIsAppTransition.invoke(cap))) {
                forceWhy = "appTransition";
                return false;
            }
            boolean ok = mSysNeedBlur == null || Boolean.TRUE.equals(mSysNeedBlur.invoke(anim));
            forceWhy = ok ? "ok" : "sysNoBlur";
            return ok;
        } catch (Throwable t) {
            forceWhy = "err " + t;
            return false;
        }
    }

    /** 深浅色切换时，若原子岛正处于材质态则重走一次原版流程，让新 style 生效。 */
    private void ensureConfigHook(Class<?> cls) {
        if (configHooked) return;
        synchronized (this) {
            if (configHooked) return;
            configHooked = true;
            try {
                Class<?> c = cls;
                while (c != null && !CONTAINER.equals(c.getName())) c = c.getSuperclass();
                if (c == null) return;
                Method m = c.getDeclaredMethod("onConfigurationChanged", Configuration.class);
                hook(m).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        onConfig((View) chain.getThisObject(), (Configuration) chain.getArg(0));
                    } catch (Throwable t) {
                        warn("onConfig failed", t);
                    }
                    return r;
                });
                info("config hook installed");
            } catch (Throwable t) {
                warn("config hook failed (dark-mode switch needs island re-expand)", t);
            }
        }
    }

    private void onConfig(View v, Configuration cfg) throws Throwable {
        if (!islandOn || v == null || cfg == null) return;
        Integer cur = applied.get(v);
        if (cur == null) return;
        int want = styleFor(cfg);
        boolean night = (cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        Boolean wasNight;
        synchronized (folderNight) {
            wasNight = folderNight.get(v);
        }
        // 桌面文件夹档深浅色都是 style 0，只比 style 会漏掉切换：额外比较上次套用时的深浅色
        boolean folderFlip = want == STYLE_FOLDER && wasNight != null && wasNight != night;
        if (cur == want && !folderFlip) return;

        Object anim = readField(v, "mContainerAnimator");
        Field visible = anim == null ? null : findField(anim.getClass(), "mBlurVisible");
        if (visible == null) {
            applyStyle(v, want);
            return;
        }
        if (!visible.getBoolean(anim)) {
            applied.remove(v);
            return;
        }
        Method uba = mUpdateBlur != null && mUpdateBlur.getDeclaringClass().isInstance(anim)
                ? mUpdateBlur : findMethod(anim.getClass(), "updateBlurAppearance", boolean.class);
        if (uba == null) {
            applyStyle(v, want);
            return;
        }
        visible.setBoolean(anim, false);
        glassGen++;
        uba.invoke(anim, true);
        info("ui mode changed, reapply " + cur + " -> " + want);
    }

    /** 模块界面改了配置：对当前处于玻璃态的原子岛重走一次原版材质流程，新值立即生效。 */
    private void onConfChanged(String key) {
        if ("island_glass_debug".equals(key)) {
            DEBUG = "1".equals(sysProp("persist.land.island_glass_debug", "0").trim());
            return;
        }
        if ("island_glass_on".equals(key)) {
            boolean v = readOn();
            if (v == islandOn) return;
            islandOn = v;
            info("island master switch -> " + v);
            if (processName != null && processName.endsWith(":island")) {
                // 已改动的视图状态（材质、描边、光效、反色、去黑效果）逐项还原代价大且易漏，
                // 直接退出原子岛进程，由系统重新拉起，按新开关得到干净的原版 / 模块状态
                android.os.Process.killProcess(android.os.Process.myPid());
            }
            return;
        }
        if (key != null && key.startsWith("sb_capsule")) {
            boolean want = readLeftShiftPref();
            if (want != leftShiftPref) {
                leftShiftPref = want;
                info("island left-shift -> " + want);
                refreshLeftShiftContainers();
            }
            return;
        }
        if (key == null || !key.startsWith("island_glass")) return;
        glassGen++;
        View[] views;
        synchronized (applied) {
            views = applied.keySet().toArray(new View[0]);
        }
        info("config changed: " + key + ", live reapply x" + views.length);
        for (View v : views) {
            if (v == null) continue;
            v.post(() -> {
                try {
                    reapply(v);
                } catch (Throwable t) {
                    warn("live reapply failed", t);
                }
            });
        }
    }

    private void reapply(View v) throws Throwable {
        if (!islandOn || v == null || !applied.containsKey(v)) return;
        Object anim = readField(v, "mContainerAnimator");
        Field visible = anim == null ? null : findField(anim.getClass(), "mBlurVisible");
        if (visible == null) {
            applyStyle(v, styleFor(v.getResources().getConfiguration()));
            return;
        }
        if (!visible.getBoolean(anim)) return; // 未显示：下次出现时自然读到新值
        Method uba = mUpdateBlur != null && mUpdateBlur.getDeclaringClass().isInstance(anim)
                ? mUpdateBlur : findMethod(anim.getClass(), "updateBlurAppearance", boolean.class);
        if (uba == null) {
            applyStyle(v, styleFor(v.getResources().getConfiguration()));
            return;
        }
        visible.setBoolean(anim, false);
        uba.invoke(anim, true);
        v.invalidate();
    }

    private boolean applyStyle(View v, int style) {
        try {
            Object ok = setMaterial.invoke(v, style, contentType());
            if (Boolean.TRUE.equals(ok)) {
                lastRadius = -1f;
                applyFps(v);
                if (style == STYLE_FOLDER) applyFolderRecipe(v);
                else tuneEdgeLight(v);
                Integer prev = applied.put(v, style);
                if (prev == null || prev != style) info("setMaterial " + style);
                return true;
            }
            warn("setMaterial(" + style + ") returned " + ok + ", fallback", null);
        } catch (Throwable t) {
            warn("setMaterial(" + style + ") failed, fallback", t);
        }
        applied.remove(v);
        return false;
    }

    // 系统玻璃自带一圈内描边高光（409/411：白色、强度 0.6、宽 4、饱和 0.6，光源在正上方，所以上下直边最亮）。
    // 胶囊很扁，上下直边很长，高光显得又硬又白。这里在 setMaterial 之后重设：
    //   persist.land.island_glass_light     强度，默认 0.2（填 -1 保持系统默认）
    //   persist.land.island_glass_light_sat 饱和度（越大越带背景色），默认 0.8
    //   persist.land.island_glass_light_w   宽度，默认 2
    private Method mInnerLight;

    // 模糊度 / 折射。409/411 系统默认：blurRadius 0.008（glassLevel1_5 机型 0.058），
    // 折射强度 120，折射范围 32（离边缘多少 px 内发生折射）。填 -1 保持系统默认。
    //   persist.land.island_glass_blur     模糊半径（0~1，越大越糊）
    //   persist.land.island_glass_refr     折射强度（像素位移量，0 关闭）
    //   persist.land.island_glass_refr_r   折射范围（px）
    private Method mBlurRadius, mGlassCustom, mMaterialFps;

    private void tuneBlurRefraction(View v) {
        try {
            float blur = Math.max(0f, parseFloat("persist.land.island_glass_blur", 0f));
            if (blur >= 0) {
                if (mBlurRadius == null) mBlurRadius = View.class.getMethod("setMaterialBlurRadius", float.class);
                mBlurRadius.invoke(v, blur);
            }
            float ri = parseFloat("persist.land.island_glass_refr", -1f);
            float rr = parseFloat("persist.land.island_glass_refr_r", -1f);
            if (ri >= 0 || rr >= 0) {
                if (ri < 0) ri = 120f;
                if (rr < 0) rr = 32f;
                if (mGlassCustom == null) mGlassCustom = View.class.getMethod("setGlassEffectCustomized", float.class, float.class);
                mGlassCustom.invoke(v, ri, rr);
            }
            if (DEBUG) diag("blur=" + blur + " refr=" + ri + " range=" + rr);
        } catch (Throwable t) {
            warn("tune blur/refraction failed", t);
        }
    }

    private void tuneEdgeLight(View v) {
        tuneBlurRefraction(v);
        try {
            float intensity = parseFloat("persist.land.island_glass_light", 0.2f);
            if (intensity < 0) return;
            float sat = parseFloat("persist.land.island_glass_light_sat", 0.8f);
            int w;
            try {
                w = Integer.parseInt(sysProp("persist.land.island_glass_light_w", "2").trim());
            } catch (NumberFormatException e) {
                w = 2;
            }
            if (mInnerLight == null) {
                mInnerLight = View.class.getMethod("setGlassEffectInnerStrokeLight",
                        int.class, float.class, float.class, float.class, float.class, int.class, float.class);
            }
            mInnerLight.invoke(v, -1, intensity, 0f, -1f, -1f, w, sat);
            if (DEBUG) diag("edge light i=" + intensity + " sat=" + sat + " w=" + w);
        } catch (Throwable t) {
            warn("tune edge light failed", t);
        }
    }

    // 「桌面文件夹同款」：照搬 BBKLauncher2 强玻璃档大文件夹图标（OriginFolderIconBlurView，设备实测调用）：
    //   setMaterial(0, ct) → FPS 120 → setGlassEffectCustomized(140, 60)
    //   → InnerStrokeLight(-1, 0.45, 0, 1, 1, 4, 0.4)
    //   → setMaterialCustomized(0.02, 20, #E6E6E6 0.1 f0, #262626 0.1 f7, #FFFFFF 0 f0, 1.0, 0)   浅色
    //     深色（桌面 m.c() 分支）：(0.02, 40, #000000 0.35 f2, #BFBFBF 0.08 f0, #FFFFFF 0 f0, 1.0, 0)
    //   → TimelineEnable(true) + TimelineLight(0x19b3c6ff, 0, -5.955, 11.91)
    // 模糊 / 折射仍可用 island_glass_blur / refr / refr_r 覆盖（-1 = 文件夹原值）；边缘高光固定用文件夹参数。
    static final int STYLE_FOLDER = 0;
    private Method mCustom13, mTimelineEnable, mTimelineLight;

    // 防重入：若系统 13 参 setMaterialCustomized 内部转调 10 参版本，不能再被我们的拦截改写
    private static final ThreadLocal<Boolean> IN_RECIPE = ThreadLocal.withInitial(() -> false);

    private final java.util.Map<View, Boolean> folderNight = new java.util.WeakHashMap<>();

    private void applyFolderRecipe(View v) {
        boolean night = (v.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        synchronized (folderNight) {
            folderNight.put(v, night);
        }
        Class<?> f = float.class, i = int.class;
        boolean prevRecipe = IN_RECIPE.get();
        IN_RECIPE.set(true);
        try {
            float ri = parseFloat("persist.land.island_glass_refr", -1f);
            float rr = parseFloat("persist.land.island_glass_refr_r", -1f);
            try {
                if (mGlassCustom == null) mGlassCustom = View.class.getMethod("setGlassEffectCustomized", f, f);
                mGlassCustom.invoke(v, ri >= 0 ? ri : 140f, rr >= 0 ? rr : 60f);
            } catch (Throwable t) {
                warn("setGlassEffectCustomized failed", t);
            }
            try {
                if (mInnerLight == null) {
                    mInnerLight = View.class.getMethod("setGlassEffectInnerStrokeLight", i, f, f, f, f, i, f);
                }
                mInnerLight.invoke(v, -1, 0.45f, 0f, 1f, 1f, 4, 0.4f);
            } catch (Throwable t) {
                warn("setGlassEffectInnerStrokeLight failed", t);
            }
            float blur = Math.max(0f, parseFloat("persist.land.island_glass_blur", 0f));
            if (mCustom13 == null) {
                for (Method m : View.class.getMethods()) {
                    if (m.getName().equals("setMaterialCustomized") && m.getParameterCount() == 13) { mCustom13 = m; break; }
                }
            }
            if (mCustom13 == null) throw new NoSuchMethodException("setMaterialCustomized/13");
            if (night) {
                mCustom13.invoke(v, blur, 40f, 0x000000, 0.35f, 2, 0xBFBFBF, 0.08f, 0, 0xFFFFFF, 0f, 0, 1f, 0);
            } else {
                mCustom13.invoke(v, blur, 20f, 0xE6E6E6, 0.1f, 0, 0x262626, 0.1f, 7, 0xFFFFFF, 0f, 0, 1f, 0);
            }
            if (mTimelineEnable == null) mTimelineEnable = View.class.getMethod("setGlassEffectTimelineEnable", boolean.class);
            if (mTimelineLight == null) mTimelineLight = View.class.getMethod("setGlassEffectTimelineLight", i, f, f, f);
            mTimelineEnable.invoke(v, true);
            mTimelineLight.invoke(v, 0x19b3c6ff, 0f, -5.955f, 11.91f);
            if (DEBUG) diag("folder recipe night=" + night + " blur=" + blur + " refr=" + ri + "/" + rr);
        } catch (Throwable t) {
            warn("folder recipe failed", t);
        } finally {
            IN_RECIPE.set(prevRecipe);
        }
    }

    // 材质背景的采样刷新率。409~412 不设时走系统默认（可能低于屏幕刷新率），胶囊形状按屏幕帧率动、
    // 玻璃背景按较低帧率刷新，二者不同步就会出现撕裂感；高刷设置不同的机器表现不一样。
    //   persist.land.island_glass_fps   0=跟随当前屏幕模式（默认），或固定 60/90/120/144
    private void applyFps(View v) {
        int fps = 0;
        try {
            fps = Integer.parseInt(sysProp("persist.land.island_glass_fps", "0").trim());
        } catch (Throwable ignored) {
        }
        if (fps <= 0) {
            android.view.Display d = v.getDisplay();
            android.view.Display.Mode mode = d == null ? null : d.getMode();
            fps = mode == null ? 120 : Math.round(mode.getRefreshRate());
        }
        fps = Math.max(30, Math.min(144, fps));
        try {
            if (mMaterialFps == null) mMaterialFps = View.class.getMethod("setMaterialFPS", int.class);
            mMaterialFps.invoke(v, fps);
        } catch (Throwable t) {
            warn("setMaterialFPS failed", t);
        }
        if (DEBUG) diag("material fps=" + fps);
    }

    private static float parseFloat(String key, float def) {
        try {
            float v = Float.parseFloat(sysProp(key, String.valueOf(def)).trim());
            return Float.isFinite(v) ? v : def;
        } catch (Throwable t) {
            return def;
        }
    }

    private static int styleFor(Configuration cfg) {
        boolean night = (cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        String mode = sysProp(PROP_GLASS, "strong");
        if ("folder".equalsIgnoreCase(mode)) return STYLE_FOLDER;
        boolean strong = !"medium".equalsIgnoreCase(mode);
        return night ? (strong ? 411 : 412) : (strong ? 409 : 410);
    }

    private static boolean isContainer(Class<?> c) {
        for (; c != null && c != View.class; c = c.getSuperclass()) {
            if (CONTAINER.equals(c.getName())) return true;
        }
        return false;
    }

    private static boolean readOn() {
        return !"0".equals(sysProp(PROP_ON, "1").trim());
    }

    private static boolean readLeftShiftPref() {
        return !"0".equals(sysProp("persist.land.sb_capsule", "1").trim())
                && "1".equals(sysProp("persist.land.sb_capsule_clock_hide", "0").trim());
    }

    // ===== 右侧时间开启时原子岛胶囊向摄像头左侧伸展（仅 :island 进程） =====
    private static final String LEFT_TPL_BASE = "com.vivo.island.template.AtomMainIslandLeftTemplateBase";
    private static final String RIGHT_TPL_BASE = "com.vivo.island.template.AtomMainIslandRightTemplateBase";
    private static final String NOTIFY_HELPER = "com.vivo.island.utils.IslandNotifyHelper";
    private static final String DISPLAY_CTRL = "com.vivo.island.data.AtomIslandDisplayController";
    private static final String STATE_CTRL = "com.vivo.island.state.DynamicCapsuleStateController";
    private static final String AMBIENT_STATE = "com.vivo.island.state.IslandAmbientState";
    private static final String CAPSULE_BOUNDARY = "com.vivo.island.widget.CapsuleBoundary";
    private static final String CAPSULE_CONTENT_VIEW = "com.vivo.island.view.CapsuleContentView";

    private final Set<View> leftShiftContainers = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final Map<Object, Boolean> animRightOnLeft = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<View, Integer> savedRightPadR = Collections.synchronizedMap(new WeakHashMap<>());
    private volatile boolean wasAvoidShifted;
    private volatile int lastLeftWingW;
    private volatile int lastLeftWingState;
    private volatile int lastRightCap;
    private volatile float lastMaxLeftSpan;
    private volatile float lastCapPad;
    private volatile float lastSubW;
    private int lastRelayoutKey;
    private int relayoutRetries;

    // 反射缓存（installLeftShiftHooks 一次性初始化）
    private Field fLsMainBounds, fLsSubBounds, fLsAlignToLeft, fLsCenterCutout, fLsCapsuleHeight,
            fLsCapPadding, fLsSidePadding, fLsCapLeft, fLsCapRight, fLsTouchDelegates, fLsAppToIsland;
    private Field fCbLeft, fCbRight, fCbXOffset, fCbAnchorX;
    private Method mCbGetLeftBounds, mCbGetRealExpansion;
    private Method mCapGetDisplayBounds, mCapGetTargetBounds;
    private Field fContentVisAmount;
    private Method mContentSetVisAmount;
    private Method mTdClear, mTdAdd, mIsDuringAppToIsland, mRequestContentUpdate;
    private Field fTplCenterCutout, fTplAmbientState, fAmbientBaseState;
    private Method mBeanGetId;
    private Field fNotifyListener, fNotifyAnim, fNotifyCtx, fAmbientReason;
    private Method mAnimGetFinalMain, mAnimGetMain, mListenerOnWidthChanged;
    private Method mScGetInstance, mScGetState, mDcGetInstance, mDcGetAmbient, mDcGetMainIsland;
    private int reasonQsDrag = 21, reasonNcDrag = 22;

    private void registerLeftShiftContainer(Object anim) {
        if (anim == null || fContainer == null) return;
        try {
            Object c = fContainer.get(anim);
            if (c instanceof View) leftShiftContainers.add((View) c);
        } catch (Throwable ignored) {
        }
    }

    private void refreshLeftShiftContainers() {
        if (processName == null || !processName.endsWith(":island")) return;
        lastRelayoutKey = 0;
        relayoutRetries = 0;
        lastRightCap = 0;
        View[] views;
        synchronized (leftShiftContainers) {
            views = leftShiftContainers.toArray(new View[0]);
        }
        for (View c : views) {
            if (c == null) continue;
            c.post(() -> {
                try {
                    Object anim = readField(c, "mContainerAnimator");
                    if (anim != null) requestWingRelayout(anim);
                    Method req = mRequestContentUpdate;
                    if (req == null) req = mRequestContentUpdate = findMethod(c.getClass(), "requestContentUpdate");
                    if (req != null) req.invoke(c);
                    c.invalidate();
                } catch (Throwable t) {
                    warn("left-shift live refresh failed", t);
                }
            });
        }
    }

    private void requestWingRelayout(Object anim) {
        try {
            relayoutWing(fLsCapLeft == null ? null : fLsCapLeft.get(anim));
            relayoutWing(fLsCapRight == null ? null : fLsCapRight.get(anim));
        } catch (Throwable ignored) {
        }
    }

    private static void relayoutWing(Object v) {
        if (v instanceof View) relayoutSubtree((View) v, 0);
    }

    /** 递归标记模板子树（含 AtomMainIslandLeft/RightTemplate 及内部文本）强制重测，避免 View.measure 缓存跳过 onMeasure。 */
    private static void relayoutSubtree(View view, int depth) {
        if (view == null || depth > 5) return;
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0, n = g.getChildCount(); i < n; i++) {
                relayoutSubtree(g.getChildAt(i), depth + 1);
            }
        }
        view.requestLayout();
    }

    private void installLeftShiftHooks(ClassLoader cl) throws Throwable {
        Class<?> cac = Class.forName(ANIMATOR, false, cl);
        Class<?> cbCls = Class.forName(CAPSULE_BOUNDARY, false, cl);
        Class<?> ccvCls = Class.forName(CAPSULE_CONTENT_VIEW, false, cl);

        if (fContainer == null) fContainer = findField(cac, "mContainer");
        if (fMainCapsule == null) fMainCapsule = findField(cac, "mMainCapsule");
        if (fCapSub == null) fCapSub = findField(cac, "mCapContentSub");
        fLsMainBounds = findField(cac, "mMainBounds");
        fLsSubBounds = findField(cac, "mSubBounds");
        fLsAlignToLeft = findField(cac, "mAlignToLeft");
        fLsCenterCutout = findField(cac, "mCenterCutout");
        fLsCapsuleHeight = findField(cac, "mCapsuleHeight");
        fLsCapPadding = findField(cac, "mCapPadding");
        fLsSidePadding = findField(cac, "mSidePadding");
        fLsCapLeft = findField(cac, "mCapContentLeft");
        fLsCapRight = findField(cac, "mCapContentRight");
        fLsTouchDelegates = findField(cac, "mTouchDelegates");
        fLsAppToIsland = findField(cac, "mAppToIslandCapsuleAnimator");

        fCbLeft = findField(cbCls, "left");
        fCbRight = findField(cbCls, "right");
        fCbXOffset = findField(cbCls, "xOffset");
        fCbAnchorX = findField(cbCls, "anchorX");
        mCbGetLeftBounds = findMethod(cbCls, "getLeftBounds");
        mCbGetRealExpansion = findMethod(cbCls, "getRealExpansion");

        fContentVisAmount = findField(ccvCls, "mVisibleAmount");
        mContentSetVisAmount = findMethod(ccvCls, "setVisibleAmount", float.class);

        if (fContainer == null || fMainCapsule == null || fLsMainBounds == null || fLsAlignToLeft == null
                || fLsCenterCutout == null || fLsCapsuleHeight == null || fLsCapPadding == null
                || fLsSidePadding == null || fLsCapLeft == null || fLsCapRight == null
                || fCbLeft == null || fCbRight == null || fCbXOffset == null || fCbAnchorX == null
                || mCbGetLeftBounds == null || mCbGetRealExpansion == null
                || fContentVisAmount == null || mContentSetVisAmount == null) {
            warn("left-shift fields missing, disabled", null);
            return;
        }

        // 1. calculateBounds(CapsuleBoundary, CapsuleBoundary, int)
        Method calcBounds = findMethod(cac, "calculateBounds", cbCls, cbCls, int.class);
        if (calcBounds != null) {
            hook(calcBounds).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    Object anim = chain.getThisObject();
                    Object main = chain.getArg(0);
                    Object sub = chain.getArg(1);
                    Object st = chain.getArg(2);
                    if (main != null && sub != null && st instanceof Integer) {
                        applyLeftShiftBounds(anim, main, sub, (Integer) st);
                    }
                } catch (Throwable t) {
                    warn("left-shift calculateBounds failed", t);
                }
                return r;
            });
        }

        // 2. updateMainCapContentAppearance()
        Method updateApp = findMethod(cac, "updateMainCapContentAppearance");
        if (updateApp != null) {
            hook(updateApp).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    syncLeftShiftRightWing(chain.getThisObject());
                } catch (Throwable t) {
                    warn("left-shift updateAppearance failed", t);
                }
                return r;
            });
        }

        // 3. updateRightContentTouchRect()
        Method updateTouch = findMethod(cac, "updateRightContentTouchRect");
        if (updateTouch != null) {
            hook(updateTouch).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    updateLeftShiftTouchRect(chain.getThisObject());
                } catch (Throwable t) {
                    warn("left-shift updateTouchRect failed", t);
                }
                return r;
            });
        }

        // 4. AtomMainIslandLeftTemplateBase / RightTemplateBase onMeasure(int, int)
        try {
            Class<?> leftTpl = Class.forName(LEFT_TPL_BASE, false, cl);
            Class<?> rightTpl = Class.forName(RIGHT_TPL_BASE, false, cl);
            fTplCenterCutout = findField(leftTpl, "mCenterCutout");
            fTplAmbientState = findField(leftTpl, "mIslandAmbientState");
            Class<?> ambientCls = Class.forName(AMBIENT_STATE, false, cl);
            fAmbientBaseState = findField(ambientCls, "islandBaseState");
            fAmbientReason = findField(ambientCls, "reason");
            Field fQsDrag = findField(ambientCls, "REASON_QS_CENTER_STATE_DRAG");
            Field fNcDrag = findField(ambientCls, "REASON_NOTIFICATION_CENTER_STATE_DRAG");
            if (fQsDrag != null) reasonQsDrag = fQsDrag.getInt(null);
            if (fNcDrag != null) reasonNcDrag = fNcDrag.getInt(null);

            Method mLeftMeasure = leftTpl.getDeclaredMethod("onMeasure", int.class, int.class);
            hook(mLeftMeasure).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (!(chain.getThisObject() instanceof View) || !(chain.getArg(0) instanceof Integer)) {
                    return chain.proceed();
                }
                View v = (View) chain.getThisObject();
                int orig = (Integer) chain.getArg(0);
                int adj = leftShiftPref ? tightenWingMeasureSpec(v, orig, true) : orig;
                Object r = adj != orig ? chain.proceed(new Object[]{adj, chain.getArg(1)}) : chain.proceed();
                int st = leftShiftPref ? wingLeftShiftState(v) : 0;
                if (st != 0) {
                    int mw = v.getMeasuredWidth();
                    if (mw > 0) {
                        lastLeftWingW = mw;
                        lastLeftWingState = st;
                    }
                }
                return r;
            });
            Method mRightMeasure = rightTpl.getDeclaredMethod("onMeasure", int.class, int.class);
            hook(mRightMeasure).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (!(chain.getThisObject() instanceof View) || !(chain.getArg(0) instanceof Integer)) {
                    return chain.proceed();
                }
                View v = (View) chain.getThisObject();
                boolean eligible = leftShiftPref && wingLeftShiftState(v) != 0;
                syncRightWingPadding(v, eligible);
                if (!eligible) return chain.proceed();
                int orig = (Integer) chain.getArg(0);
                int adj = tightenWingMeasureSpec(v, orig, false);
                return adj != orig ? chain.proceed(new Object[]{adj, chain.getArg(1)}) : chain.proceed();
            });
        } catch (Throwable t) {
            warn("left-shift template measure hooks failed", t);
        }

        // 5. IslandNotifyHelper.doStatusBarAvoidanceForIsland()
        try {
            Class<?> helperCls = Class.forName(NOTIFY_HELPER, false, cl);
            fNotifyListener = findField(helperCls, "mIslandServiceListener");
            fNotifyAnim = findField(helperCls, "mAbsContainerAnimator");
            fNotifyCtx = findField(helperCls, "mContext");
            Class<?> scCls = Class.forName(STATE_CTRL, false, cl);
            Class<?> dcCls = Class.forName(DISPLAY_CTRL, false, cl);
            mScGetInstance = findMethod(scCls, "getInstance");
            mScGetState = findMethod(scCls, "getState");
            mDcGetInstance = findMethod(dcCls, "getInstance");
            mDcGetAmbient = findMethod(dcCls, "getIslandAmbientState");
            mDcGetMainIsland = findMethod(dcCls, "getMainIsland");
            if (fAmbientReason == null) {
                Class<?> ambientCls = Class.forName(AMBIENT_STATE, false, cl);
                fAmbientReason = findField(ambientCls, "reason");
            }
            Method avoid = findMethod(helperCls, "doStatusBarAvoidanceForIsland");
            if (avoid != null) {
                hook(avoid).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    if (!leftShiftPref && !wasAvoidShifted) return chain.proceed();
                    try {
                        if (handleLeftShiftAvoidance(chain.getThisObject())) return null;
                    } catch (Throwable t) {
                        warn("left-shift avoidance failed, fallback", t);
                    }
                    return chain.proceed();
                });
            }
        } catch (Throwable t) {
            warn("left-shift avoidance hook failed", t);
        }
        info("island left-shift hooks installed (pref=" + leftShiftPref + ")");
    }

    private boolean shouldLeftShift(Object anim) throws IllegalAccessException {
        if (!leftShiftPref) return false;
        Object cObj = fContainer.get(anim);
        if (!(cObj instanceof View)) return false;
        View c = (View) cObj;
        leftShiftContainers.add(c);
        if (c.getWidth() <= 0) return false;
        if (c.getResources().getConfiguration().orientation != Configuration.ORIENTATION_PORTRAIT) return false;
        if (c.getLayoutDirection() != View.LAYOUT_DIRECTION_LTR) return false;
        return !fLsAlignToLeft.getBoolean(anim);
    }

    private void applyLeftShiftBounds(Object anim, Object main, Object sub, int state) throws IllegalAccessException {
        Object cObj = fContainer.get(anim);
        if (cObj instanceof View) leftShiftContainers.add((View) cObj);
        if (!shouldLeftShift(anim)) {
            animRightOnLeft.put(anim, Boolean.FALSE);
            return;
        }
        if (state == 0) {
            animRightOnLeft.put(anim, Boolean.FALSE);
            return;
        }
        if (state == 4) {
            // 展开大卡保持居中；保留之前的 rightOnLeft 标记让收起态右翼在淡出期间不跳回右侧
            return;
        }
        View c = (View) cObj;
        int containerW = c.getWidth();
        float anchorX = containerW / 2f;
        float capH = fLsCapsuleHeight.getInt(anim);
        float halfCutout = fLsCenterCutout.getInt(anim) / 2f;
        if (halfCutout <= 0f) halfCutout = capH / 2f;
        float camLeft = anchorX - halfCutout;
        float rightHalf = Math.max(halfCutout, capH / 2f);
        float density = c.getResources().getDisplayMetrics().density;
        float minLeft = Math.max(fLsSidePadding.getInt(anim), Math.round(14f * density));
        float maxLeftSpan = Math.max(0f, camLeft - minLeft);

        if (state == 1) {
            // 过渡态同样锁定右侧端帽贴合摄像头，避免切换瞬间挤向摄像头右侧
            fCbRight.setFloat(main, rightHalf);
            fCbXOffset.setFloat(main, 0f);
            animRightOnLeft.put(anim, Boolean.TRUE);
            return;
        }
        if (state != 2 && state != 3) return;

        View leftV = (View) fLsCapLeft.get(anim);
        View rightV = (View) fLsCapRight.get(anim);
        float wL = leftV == null ? 0f : leftV.getWidth();
        float wR = rightV == null ? 0f : rightV.getWidth();
        float capPad = fLsCapPadding.getInt(anim);
        float gap = leftShiftGap(wL, wR, capPad);
        float need = wL + gap + wR;

        float subL = fCbLeft.getFloat(sub);
        float subR = fCbRight.getFloat(sub);
        float subW = subL + subR;
        float availMain = state == 3 ? Math.max(0f, maxLeftSpan - subW - capPad) : maxLeftSpan;

        lastMaxLeftSpan = maxLeftSpan;
        if (capPad > 0f) lastCapPad = capPad;
        if (subW > 0f) lastSubW = subW;
        if (wL > 0f) {
            lastLeftWingW = Math.round(wL);
            lastLeftWingState = state;
        }

        // 单胶囊与系统双胶囊一律 100% 伸展在摄像头左侧，main.right 始终锁定贴合摄像头右侧半圆端帽，绝不回退到右侧
        float clampedNeed = Math.min(need, availMain);
        float mLeft = Math.max(rightHalf, halfCutout + clampedNeed);
        fCbLeft.setFloat(main, mLeft);
        fCbRight.setFloat(main, rightHalf);
        fCbXOffset.setFloat(main, 0f);
        if (state == 3) {
            fCbXOffset.setFloat(sub, -mLeft - capPad - subR);
        } else {
            fCbXOffset.setFloat(sub, 0f);
        }
        animRightOnLeft.put(anim, Boolean.TRUE);

        // 若单/双胶囊切换或左翼变更导致实测宽度超预算（或右翼可释放更多余量），触发一次闭环重测，让内部文本自然省略/跑马灯
        boolean isLiveBounds = main == fLsMainBounds.get(anim);
        if (isLiveBounds) {
            boolean overflow = need > availMain + 1f;
            boolean canExpandRight = !overflow && lastRightCap > 0 && wR > 0f
                    && wR >= lastRightCap - 2f && (availMain - wL - gap) > lastRightCap + 10f;
            if (overflow || canExpandRight) {
                int key = state * 1000003 ^ Math.round(wL) * 31 ^ Math.round(wR) * 17 ^ Math.round(availMain);
                if (key != lastRelayoutKey) {
                    lastRelayoutKey = key;
                    relayoutRetries = 0;
                }
                if (relayoutRetries < 2) {
                    relayoutRetries++;
                    c.post(() -> {
                        try {
                            requestWingRelayout(anim);
                            Method req = mRequestContentUpdate;
                            if (req == null) req = mRequestContentUpdate = findMethod(c.getClass(), "requestContentUpdate");
                            if (req != null) req.invoke(c);
                        } catch (Throwable ignored) {
                        }
                    });
                }
            } else {
                relayoutRetries = 0;
            }
        }
    }

    private void syncLeftShiftRightWing(Object anim) throws Throwable {
        if (!Boolean.TRUE.equals(animRightOnLeft.get(anim))) return;
        View c = (View) fContainer.get(anim);
        View leftV = (View) fLsCapLeft.get(anim);
        View rightV = (View) fLsCapRight.get(anim);
        Object mainCap = fMainCapsule.get(anim);
        if (c == null || leftV == null || rightV == null || mainCap == null || c.getWidth() <= 0) return;
        if (c.getLayoutDirection() != View.LAYOUT_DIRECTION_LTR) return;

        if (mCapGetDisplayBounds == null) mCapGetDisplayBounds = findMethod(mainCap.getClass(), "getDisplayBounds");
        if (mCapGetDisplayBounds == null) return;
        Object disp = mCapGetDisplayBounds.invoke(mainCap);
        if (disp == null) return;

        float anchorX = fCbAnchorX.getFloat(disp);
        if (anchorX <= 0f) anchorX = c.getWidth() / 2f;
        float halfCutout = fLsCenterCutout.getInt(anim) / 2f;
        if (halfCutout <= 0f) halfCutout = fLsCapsuleHeight.getInt(anim) / 2f;
        float camLeft = anchorX + fCbXOffset.getFloat(disp) - halfCutout;
        float leftB = (Float) mCbGetLeftBounds.invoke(disp);
        float wL = leftV.getWidth();
        float wR = rightV.getWidth();
        float gap = leftShiftGap(wL, wR, fLsCapPadding.getInt(anim));
        // 严防动画缩入或重测前一帧右翼越过 camLeft 踩到摄像头挖孔
        float rEdge = Math.min(camLeft, leftB + wL + gap + wR);
        rightV.setTranslationX(rEdge - c.getWidth());
        float leftVis = fContentVisAmount.getFloat(leftV);
        mContentSetVisAmount.invoke(rightV, leftVis);
    }

    private void syncLeftShiftDuringAppAnim(Object anim) {
        if (!Boolean.TRUE.equals(animRightOnLeft.get(anim))) return;
        if (fLsAppToIsland == null) return;
        try {
            Object appAnim = fLsAppToIsland.get(anim);
            if (appAnim == null) return;
            if (mIsDuringAppToIsland == null) {
                mIsDuringAppToIsland = findMethod(appAnim.getClass(), "isDuringAppToIslandAnim");
            }
            if (mIsDuringAppToIsland != null && Boolean.TRUE.equals(mIsDuringAppToIsland.invoke(appAnim))) {
                syncLeftShiftRightWing(anim);
            }
        } catch (Throwable ignored) {
        }
    }

    private int getCurrentIslandState() {
        try {
            if (mScGetInstance != null && mScGetState != null) {
                Object sc = mScGetInstance.invoke(null);
                if (sc != null) {
                    Object st = mScGetState.invoke(sc);
                    if (st instanceof Integer) return (Integer) st;
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private void updateLeftShiftTouchRect(Object anim) throws Throwable {
        if (!Boolean.TRUE.equals(animRightOnLeft.get(anim))) return;
        int curState = getCurrentIslandState();
        if (curState == 4) return;
        if (fLsTouchDelegates == null) return;
        Object td = fLsTouchDelegates.get(anim);
        Object mainBounds = fLsMainBounds.get(anim);
        View c = (View) fContainer.get(anim);
        View leftV = (View) fLsCapLeft.get(anim);
        View rightV = (View) fLsCapRight.get(anim);
        if (td == null || mainBounds == null || c == null || leftV == null || rightV == null) return;

        if (mTdClear == null) mTdClear = findMethod(td.getClass(), "clear");
        if (mTdAdd == null) mTdAdd = findMethod(td.getClass(), "add", TouchDelegate.class);
        if (mTdClear == null || mTdAdd == null) return;

        float anchorX = fCbAnchorX.getFloat(mainBounds);
        if (anchorX <= 0f) {
            Object mainCap = fMainCapsule.get(anim);
            if (mainCap != null) {
                if (mCapGetTargetBounds == null) mCapGetTargetBounds = findMethod(mainCap.getClass(), "getTargetBounds");
                Object tb = mCapGetTargetBounds == null ? null : mCapGetTargetBounds.invoke(mainCap);
                if (tb != null) anchorX = fCbAnchorX.getFloat(tb);
            }
        }
        if (anchorX <= 0f) anchorX = c.getWidth() / 2f;
        float xOff = fCbXOffset.getFloat(mainBounds);
        int leftB = Math.round(anchorX + xOff - fCbLeft.getFloat(mainBounds));
        int rightB = Math.round(anchorX + xOff + fCbRight.getFloat(mainBounds));
        int split = Math.max(leftB, Math.min(rightB, leftB + leftV.getWidth()));

        mTdClear.invoke(td);
        Rect rectLeft = new Rect(leftB, 0, split, leftV.getHeight());
        Rect rectRight = new Rect(split, 0, rightB, rightV.getHeight());
        mTdAdd.invoke(td, new TouchDelegate(rectRight, rightV));
        mTdAdd.invoke(td, new TouchDelegate(rectLeft, leftV));
        if (curState == 3 && fLsSubBounds != null && fCapSub != null) {
            Object subBounds = fLsSubBounds.get(anim);
            Object subObj = fCapSub.get(anim);
            if (subBounds != null && subObj instanceof View) {
                View subV = (View) subObj;
                float subXOff = fCbXOffset.getFloat(subBounds);
                int subL = Math.round(anchorX + subXOff - fCbLeft.getFloat(subBounds));
                int subR = Math.round(anchorX + subXOff + fCbRight.getFloat(subBounds));
                if (subR > subL && subV.getHeight() > 0) {
                    mTdAdd.invoke(td, new TouchDelegate(new Rect(subL, 0, subR, subV.getHeight()), subV));
                }
            }
        }
        c.setTouchDelegate((TouchDelegate) td);
    }

    private static float leftShiftGap(float wL, float wR, float capPad) {
        return (wL > 0f && wR > 0f) ? Math.round(capPad * 0.55f) : 0f;
    }

    /** 竖屏 LTR 且处于单胶囊（2）或系统双胶囊（3）态时返回状态码，其余返回 0。 */
    private int wingLeftShiftState(View v) {
        try {
            if (fTplAmbientState == null || fAmbientBaseState == null || fTplCenterCutout == null) return 0;
            if (v.getResources().getConfiguration().orientation != Configuration.ORIENTATION_PORTRAIT) return 0;
            if (v.getLayoutDirection() != View.LAYOUT_DIRECTION_LTR) return 0;
            Object amb = fTplAmbientState.get(v);
            if (amb == null) return 0;
            int st = fAmbientBaseState.getInt(amb);
            return (st == 2 || st == 3) ? st : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 右翼左置时不再紧贴右侧胶囊圆角，收紧多余的尾部留白（mTextPadding）以释放文案空间；关闭时立即还原。 */
    private void syncRightWingPadding(View v, boolean compact) {
        if (compact) {
            int compactR = Math.round(2f * v.getResources().getDisplayMetrics().density);
            int curR = v.getPaddingRight();
            if (curR > compactR) {
                savedRightPadR.put(v, curR);
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), compactR, v.getPaddingBottom());
            }
        } else if (!savedRightPadR.isEmpty()) {
            Integer origR = savedRightPadR.remove(v);
            if (origR != null && v.getPaddingRight() != origR) {
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), origR, v.getPaddingBottom());
            }
        }
    }

    private int tightenWingMeasureSpec(View v, int wSpec, boolean isLeftWing) {
        try {
            int st = wingLeftShiftState(v);
            if (st == 0) return wSpec;
            int screenW = v.getResources().getDisplayMetrics().widthPixels;
            int cutout = fTplCenterCutout.getInt(v);
            float density = v.getResources().getDisplayMetrics().density;
            float camLeft = screenW / 2f - cutout / 2f;
            float minLeft = Math.round(14f * density);
            float maxLeftSpan = lastMaxLeftSpan > 0f ? lastMaxLeftSpan : Math.max(0f, camLeft - minLeft);
            float capPad = lastCapPad > 0f ? lastCapPad : Math.round(6f * density);
            float subW = lastSubW > 0f ? lastSubW : Math.round(32f * density);
            float availMain = st == 3 ? Math.max(0f, maxLeftSpan - subW - capPad) : maxLeftSpan;
            int gapReserve = Math.round(capPad * 0.55f);
            int usable = Math.max(0, (int) Math.floor(availMain) - gapReserve);
            if (usable <= 0) return wSpec;

            int leftCap = (int) (usable * (st == 3 ? 0.46f : 0.49f));
            int limit;
            if (isLeftWing) {
                // 单胶囊上限 0.49（~254px，完整容纳多通知双图标+徽标），双胶囊上限 0.46（~178px）
                limit = leftCap;
            } else {
                // 右翼严格按剩余空间 usable - min(wL, leftCap) 动态分配，保证单/双胶囊永不超预算
                int leftW = (lastLeftWingState == st && lastLeftWingW > 0)
                        ? Math.min(lastLeftWingW, leftCap) : leftCap;
                limit = Math.max(0, usable - leftW);
                lastRightCap = limit;
            }
            if (limit <= 0) return wSpec;
            int mode = View.MeasureSpec.getMode(wSpec);
            int size = View.MeasureSpec.getSize(wSpec);
            if (mode == View.MeasureSpec.UNSPECIFIED) {
                return View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST);
            }
            if (size > limit) {
                return View.MeasureSpec.makeMeasureSpec(limit, mode);
            }
        } catch (Throwable ignored) {
        }
        return wSpec;
    }

    private boolean handleLeftShiftAvoidance(Object helper) throws Throwable {
        if (fNotifyListener == null || fNotifyAnim == null || fNotifyCtx == null
                || mScGetInstance == null || mScGetState == null
                || mDcGetInstance == null || mDcGetAmbient == null || mDcGetMainIsland == null
                || fAmbientReason == null) {
            return false;
        }
        Object listener = fNotifyListener.get(helper);
        Object anim = fNotifyAnim.get(helper);
        Object ctxObj = fNotifyCtx.get(helper);
        if (listener == null || anim == null || !(ctxObj instanceof Context)) return false;
        Context ctx = (Context) ctxObj;
        boolean portrait = ctx.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
        boolean ltr = ctx.getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_LTR;
        if ((!portrait || !ltr) && !wasAvoidShifted) return false;

        Object sc = mScGetInstance.invoke(null);
        Object dc = mDcGetInstance.invoke(null);
        if (sc == null || dc == null) return false;
        int state = (Integer) mScGetState.invoke(sc);
        Object ambient = mDcGetAmbient.invoke(dc);
        int reason = ambient == null ? 0 : fAmbientReason.getInt(ambient);
        if (reason == reasonQsDrag || reason == reasonNcDrag) return true;
        if (state == 4) return portrait; // 竖屏展开大卡保持与原版一致（不上报），横屏交原版

        if (mAnimGetFinalMain == null) mAnimGetFinalMain = findMethod(anim.getClass(), "getFinalMainBounds");
        if (mAnimGetMain == null) mAnimGetMain = findMethod(anim.getClass(), "getMainBounds");
        if (mListenerOnWidthChanged == null) {
            mListenerOnWidthChanged = findMethod(listener.getClass(), "onIslandWidthChangedListener",
                    float.class, float.class, String.class);
        }
        if (mAnimGetFinalMain == null || mListenerOnWidthChanged == null) return false;

        Object finalMain = mAnimGetFinalMain.invoke(anim);
        if (finalMain == null) return false;
        Object targetMain = mAnimGetMain == null ? null : mAnimGetMain.invoke(anim);
        float screenW = ctx.getResources().getDisplayMetrics().widthPixels;
        float anchorX = targetMain != null ? fCbAnchorX.getFloat(targetMain) : 0f;
        if (anchorX <= 0f) anchorX = fCbAnchorX.getFloat(finalMain);
        if (anchorX <= 0f) anchorX = screenW / 2f;

        float expM = (Float) mCbGetRealExpansion.invoke(finalMain);
        float xOffM = fCbXOffset.getFloat(finalMain);
        float leftB = anchorX + xOffM - fCbLeft.getFloat(finalMain) * expM;
        float rightB = anchorX + xOffM + fCbRight.getFloat(finalMain) * expM;
        if (state == 3 && fLsSubBounds != null) {
            Object subB = fLsSubBounds.get(anim);
            if (subB != null) {
                float expS = (Float) mCbGetRealExpansion.invoke(subB);
                float xOffS = fCbXOffset.getFloat(subB);
                float subL = anchorX + xOffS - fCbLeft.getFloat(subB) * expS;
                float subR = anchorX + xOffS + fCbRight.getFloat(subB) * expS;
                leftB = Math.min(leftB, subL);
                rightB = Math.max(rightB, subR);
            }
        }
        float width = state == 0 ? 0f : Math.max(0f, rightB - leftB);
        float tx = state == 0 ? 0f : ((leftB + rightB) / 2f) - (screenW / 2f);
        if (!leftShiftPref || !portrait || !ltr) tx = 0f;
        wasAvoidShifted = Math.abs(tx) > 0.5f;

        Object mainBean = mDcGetMainIsland.invoke(dc);
        String id = "";
        if (mainBean != null) {
            if (mBeanGetId == null) mBeanGetId = findMethod(mainBean.getClass(), "getId");
            Object idObj = mBeanGetId == null ? null : mBeanGetId.invoke(mainBean);
            if (idObj != null) id = idObj.toString();
        }
        mListenerOnWidthChanged.invoke(listener, width, tx, id);
        if (DEBUG) diag("avoidance state=" + state + " w=" + width + " tx=" + tx + " [" + leftB + "," + rightB + "]");
        return true;
    }

    private static String sysProp(String key, String def) {
        return Conf.get(key, def); // LSPosed 远程偏好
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

    private static Method findMethod(Class<?> c, String name, Class<?>... types) {
        for (; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static Object readField(Object o, String name) throws IllegalAccessException {
        Field f = findField(o.getClass(), name);
        return f == null ? null : f.get(o);
    }

    private Field fContainer;

    // 音乐展开卡片 IslandMusicWidget 内有一个纯黑的 #background_show 盖在材质上：材质可见时清掉其背景，材质关闭时恢复
    private final java.util.WeakHashMap<View, android.graphics.drawable.Drawable> hiddenBg = new java.util.WeakHashMap<>();
    private long lastBgScan;

    private void fixOpaqueBackgrounds(Object anim) {
        try {
            if (fContainer == null) return;
            Object c = fContainer.get(anim);
            if (!(c instanceof View)) return;
            boolean blur = fBlurVisible.getBoolean(anim);
            if (!blur) {
                if (hiddenBg.isEmpty()) return;
                for (java.util.Map.Entry<View, android.graphics.drawable.Drawable> e : hiddenBg.entrySet()) {
                    if (e.getKey() != null) e.getKey().setBackground(e.getValue());
                }
                hiddenBg.clear();
                diag("restore opaque backgrounds");
                return;
            }
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastBgScan < 250) return;
            lastBgScan = now;
            scanBg((View) c, 0);
        } catch (Throwable t) {
            Log.w(TAG, "fixOpaqueBackgrounds failed", t);
        }
    }

    private void scanBg(View v, int d) {
        if (d > 14) return;
        if (v.getId() != View.NO_ID && !hiddenBg.containsKey(v)) {
            android.graphics.drawable.Drawable bg = v.getBackground();
            if (bg instanceof android.graphics.drawable.ColorDrawable
                    && Color.alpha(((android.graphics.drawable.ColorDrawable) bg).getColor()) > 0
                    && "background_show".equals(entryName(v))) {
                hiddenBg.put(v, bg);
                v.setBackground(null);
                info("cleared opaque background_show (" + Integer.toHexString(((android.graphics.drawable.ColorDrawable) bg).getColor()) + ")");
            }
        }
        if (v instanceof android.view.ViewGroup && v.getVisibility() != View.GONE) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) scanBg(g.getChildAt(i), d + 1);
        }
    }

    // 计时器/充电等带"光效"的胶囊：两层全宽光效 View 盖在材质上显示成黑色。材质可见时把它们隐藏（alpha=0），材质关闭时还原
    private Field fSmallLight, fBigLight;
    private Method mUpdateBlur;
    private final java.util.WeakHashMap<View, Float> hiddenLight = new java.util.WeakHashMap<>();

    private void fixEffectLights(Object anim) {
        try {
            boolean blur = fBlurVisible.getBoolean(anim);
            fixLightField(anim, fSmallLight, blur);
            fixLightField(anim, fBigLight, blur);
        } catch (Throwable t) {
            Log.w(TAG, "fixEffectLights failed", t);
        }
    }

    private void fixLightField(Object anim, Field f, boolean blur) throws IllegalAccessException {
        if (f == null) return;
        Object o = f.get(anim);
        if (!(o instanceof View)) return;
        View v = (View) o;
        if (blur) {
            if (!hiddenLight.containsKey(v)) {
                hiddenLight.put(v, v.getAlpha());
                diag("hide effect light " + entryName(v));
            }
            if (v.getAlpha() != 0f) v.setAlpha(0f);
        } else {
            Float a = hiddenLight.remove(v);
            if (a != null) {
                v.setAlpha(a);
                diag("restore effect light " + entryName(v));
            }
        }
    }

    // 小胶囊静止后原版不再调用 updateBlurAppearance；若上一次恰好在过渡期被关掉材质，就会一直停在黑/透明，需点一下才恢复。
    // 绘制时发现材质关着但满足强制条件，就补调一次（post 到下一帧，限流 300ms）。
    private long lastRevive;

    private void reviveStuckBlur(final Object anim) {
        try {
            if (mUpdateBlur == null || fContainer == null || fBlurVisible.getBoolean(anim)) return;
            if (!shouldForce(anim)) return;
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastRevive < 300) return;
            lastRevive = now;
            Object c = fContainer.get(anim);
            if (!(c instanceof View)) return;
            ((View) c).post(() -> {
                try {
                    if (!fBlurVisible.getBoolean(anim) && shouldForce(anim)) {
                        mUpdateBlur.invoke(anim, true);
                        ((View) c).invalidate();
                        diag("revived stuck blur");
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "revive blur failed", t);
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "reviveStuckBlur failed", t);
        }
    }

    private volatile String forceWhy = "";

    // ---- "从黑底中还原透明度"（unpremultiply-from-black）----
    // 这些素材是按"画在纯黑胶囊上"设计的：可见颜色 = 预乘 rgb。
    // 输出预乘 (rgb, max(r,g,b))：叠在黑色上与原图逐像素完全一致，叠在玻璃上则只剩光本身，没有黑底、也不会变暗。
    private static final String UNBLACK_AGSL =
            "uniform shader content;\n"
            + "half4 main(float2 p) {\n"
            + "  half4 c = content.eval(p);\n"
            + "  half m = max(max(c.r, c.g), c.b);\n"
            + "  if (m < 0.004) return half4(0.0);\n"
            + "  return half4(c.rgb, m);\n"
            + "}\n";
    private android.graphics.RenderEffect unblackFx;
    private final Map<View, android.graphics.RenderEffect> theirFx = Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<Boolean> SELF_FX = ThreadLocal.withInitial(() -> false);
    private volatile boolean fxHooked;

    private android.graphics.RenderEffect unblack() {
        if (unblackFx == null) {
            unblackFx = android.graphics.RenderEffect.createRuntimeShaderEffect(
                    new android.graphics.RuntimeShader(UNBLACK_AGSL), "content");
        }
        return unblackFx;
    }

    private android.graphics.RenderEffect composed(View v) {
        android.graphics.RenderEffect t = theirFx.get(v);
        return t == null ? unblack() : android.graphics.RenderEffect.createChainEffect(unblack(), t);
    }

    // 记录原版（光效 SDK 等）自己设置的 RenderEffect，我们的效果与之串联而不是覆盖
    private void installFxHook() {
        if (fxHooked) return;
        fxHooked = true;
        try {
            Method m = View.class.getMethod("setRenderEffect", android.graphics.RenderEffect.class);
            hook(m).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                if (SELF_FX.get() || !islandOn) return chain.proceed();
                View v = (View) chain.getThisObject();
                android.graphics.RenderEffect e = (android.graphics.RenderEffect) chain.getArg(0);
                if (e == null) theirFx.remove(v); else theirFx.put(v, e);
                if (keyed.containsKey(v)) return chain.proceed(new Object[]{composed(v)});
                return chain.proceed();
            });
            info("View.setRenderEffect hooked");
        } catch (Throwable t) {
            warn("setRenderEffect hook failed", t);
        }
    }
    private final Map<View, Integer> keyed = Collections.synchronizedMap(new WeakHashMap<>());
    private final java.util.WeakHashMap<View, Boolean> pagViews = new java.util.WeakHashMap<>();
    private long lastPagScan;

    private void fixLumaKey(Object anim) {
        try {
            boolean blur = fBlurVisible.getBoolean(anim);
            // 充电 PAG（TextureView）：材质可见时去黑（光效 View 已回退为 alpha=0 隐藏，不在这里处理）
            Object c = fContainer == null ? null : fContainer.get(anim);
            long now = android.os.SystemClock.uptimeMillis();
            if (c instanceof View && now - lastPagScan > 250) {
                lastPagScan = now;
                findPag((View) c, 0);
            }
            if (!pagViews.isEmpty()) {
                for (View v : new java.util.ArrayList<>(pagViews.keySet())) {
                    if (v != null) setKey(v, blur);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "fixLumaKey failed", t);
        }
    }

    private void findPag(View v, int d) {
        if (d > 14) return;
        if (v instanceof android.view.TextureView && v.getClass().getName().endsWith("PAGView")) pagViews.put(v, Boolean.TRUE);
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) findPag(g.getChildAt(i), d + 1);
        }
    }

    private void setKey(View v, boolean on) {
        boolean has = keyed.containsKey(v);
        if (on == has) return;
        boolean prevSelf = SELF_FX.get();
        SELF_FX.set(true);
        try {
            if (on) {
                keyed.put(v, 0);
                v.setRenderEffect(composed(v));
            } else {
                keyed.remove(v);
                v.setRenderEffect(theirFx.get(v));
            }
        } catch (Throwable t) {
            keyed.remove(v);
            Log.w(TAG, "unblack failed on " + entryName(v), t);
        } finally {
            SELF_FX.set(prevSelf);
        }
        v.invalidate();
        diag((on ? "unblack on " : "unblack off ") + v.getClass().getSimpleName() + " " + entryName(v));
    }

    // 材质 contentType：0=纯 SurfaceFlinger 窗口模糊（首次出现要等几帧，期间透明）；
    // 4=窗口模糊 + 应用内 no-delay 背景模糊兜底（vivo 用来消除首帧延迟）。默认 4，可用 prop 切回 0。
    private static int contentType() {
        try {
            int ct = Integer.parseInt(sysProp("persist.land.island_glass_ct", "2").trim());
            return ct >= 0 && ct <= 2 ? ct : 2;
        } catch (Throwable t) {
            return 2;
        }
    }

    private static String entryName(View v) {
        try {
            return v.getResources().getResourceEntryName(v.getId());
        } catch (Throwable t) {
            return null;
        }
    }

    // 诊断日志：persist.land.island_glass_debug=1 时启用，去重 + 限流（每秒最多 20 条），只写 logcat
    private String lastDiag;
    private long diagWindow;
    private int diagCount;

    private synchronized void diag(String s) {
        if (!DEBUG) return;
        if (s.equals(lastDiag)) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - diagWindow > 1000) { diagWindow = now; diagCount = 0; }
        if (++diagCount > 20) return;
        lastDiag = s;
        Log.i(TAG, "[diag] " + s);
    }

    // 同时写 logcat 与 LSPosed 模块日志
    private void info(String s) {
        Log.i(TAG, s);
        try { log(Log.INFO, TAG, s); } catch (Throwable ignored) { }
    }

    private void warn(String s, Throwable t) {
        Log.w(TAG, s, t);
        try { log(Log.WARN, TAG, s, t); } catch (Throwable ignored) { }
    }

    private void error(String s, Throwable t) {
        Log.e(TAG, s, t);
        try { log(Log.ERROR, TAG, s, t); } catch (Throwable ignored) { }
    }
}
