package io.github.luze0y.fucsuperx;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.CompositionSamplingListener;
import android.view.Display;
import android.view.SurfaceControl;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageSwitcher;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * 原子岛液态玻璃（ColorOS 17 流体云质感：原生纯黑底液态玻璃 + 胶囊/大卡动态分层 + 莫奈取色光晕，
 * 仅运行在 com.vivo.systemuiplugin:island 进程）。
 *
 * 统一材质管线（主容器 mContainer 动态分层 + 莫奈双通道；副胶囊 mCapContentSub 固定 f=0 中性态）：
 *   setMaterial(0, 2)
 *   -> setMaterialFPS(fps)
 *   -> setGlassEffectCustomized(effRefr, effRefrR)
 *   -> setGlassEffectInnerStrokeLight(strokeColor, effLight, 0f, -1f, -1f, lightW, 0.35f)
 *   -> setMaterialCustomized(effBlur, effSat, 0xFF000000, effOpacity, 0, mask2Color, mask2Op, 0, 0xFFFFFF, 0f, 0, 1.0f, 0)
 *
 * 底层修复与视觉增强全部按 ContainerAnimatorCommon 实例（Holder 状态机）管理，支持无重启 100% 无损热还原：
 *   1. GlassPaint：材质可见且非圆点时置透明，记录原色/渐变，关开关或入圆点态立即无损还原；
 *   2. 摄像头小圆点态（isDot）：清材质区域、清副胶囊玻璃并恢复纯黑；
 *   3. 过渡动画保玻璃、逐帧主/副胶囊材质区域同步与卡滞自愈（内建常开）；
 *   4. 音乐卡片 #background_show 去黑底：备份原 Drawable，关闭或退出玻璃态时还原；
 *   5. 充电 PAG 去黑底（UNBLACK_AGSL）：仅限 :island 进程容器子树内 PAGView，备份原 RenderEffect；
 *   6. 两层光效（smallEffectLightView / bigEffectLightView）：备份并还原原 alpha；
 *   7. 外描边 mStrokePaint 压制/还原，双胶囊黏连桥 mStickyPath 按小胶囊基准黑底补绘过渡桥；
 *   8. ColorOS 17 胶囊/大卡分层（adaptive=1）：小胶囊深黑融孔，展开大卡上黑下透渐变 + 底部宽幅云雾内泛光；
 *   9. 莫奈取色光晕（monet=1）：16x16 复用采样 + 24 桶色相聚类，写入 Mask_2/InnerStrokeLight/底弧光并 280ms 缓动；
 *  10. 亮背景自动反相（默认关闭零开销）：开启时注册 CompositionSamplingListener，关闭立即注销并还原 layerType。
 */
final class IslandGlass {
    static final String PROP_ON = "persist.land.island_glass_on";
    static final String PROP_TRANSPARENCY = "persist.land.island_glass_transparency";
    static final String PROP_BLUR = "persist.land.island_glass_blur";
    static final String PROP_SAT = "persist.land.island_glass_sat";
    static final String PROP_REFR = "persist.land.island_glass_refr";
    static final String PROP_REFR_R = "persist.land.island_glass_refr_r";
    static final String PROP_LIGHT = "persist.land.island_glass_light";
    static final String PROP_LIGHT_W = "persist.land.island_glass_light_w";
    static final String PROP_FPS = "persist.land.island_glass_fps";
    static final String PROP_AUTO_INVERT = "persist.land.island_glass_auto_invert";
    static final String PROP_ADAPTIVE = "persist.land.island_glass_adaptive";
    static final String PROP_MONET = "persist.land.island_glass_monet";
    static final String PROP_DEBUG = "persist.land.island_glass_debug";

    private static final String TAG = "FucSuperX";
    private static final String CONTAINER = "com.vivo.island.view.DynamicCapsuleContainer";
    private static final String ANIMATOR = "com.vivo.island.animation.ContainerAnimatorCommon";
    private static final int CT_BACKDROP = 2;
    private static final float LIGHT_SAT = 0.35f;
    private static final float SMALL_MAX_H = 140f;
    private static final float INVERT_HI = 0.6f;
    private static final float INVERT_LO = 0.5f;

    // ColorOS 17 展开大卡渐变遮罩与底部宽幅云雾内泛光常量
    private static final float[] VEIL_STOPS = {0f, 0.32f, 0.56f, 0.74f, 1f};
    private static final float[] GLOW_STOPS = {0f, 0.45f, 0.80f, 1f};
    private static final float[] CORE_STOPS = {0f, 0.38f, 0.72f, 1f};
    private static final int COOL_WHITE_RGB = 0xF2F6FF;

    // 莫奈取色采样与 280ms 缓动常量
    private static final int SAMPLE_SIZE = 16;
    private static final long MONET_ANIM_MS = 280L;
    private static final long MONET_SCAN_INTERVAL_MS = 250L;
    private static final long MONET_RESCAN_DELAY_MS = 260L;

    // 充电 PAG 预乘去黑底：输出 (rgb, max(r,g,b))，叠在任意浓度黑底上无黑框且高浓度等价原图
    private static final String UNBLACK_AGSL =
            "uniform shader content;\n"
            + "half4 main(float2 p) {\n"
            + "  half4 c = content.eval(p);\n"
            + "  half m = max(max(c.r, c.g), c.b);\n"
            + "  if (m < 0.004) return half4(0.0);\n"
            + "  return half4(c.rgb, m);\n"
            + "}\n";

    private static final ThreadLocal<Boolean> IN_APPLY = ThreadLocal.withInitial(() -> false);
    private static final ThreadLocal<Boolean> SELF_FX = ThreadLocal.withInitial(() -> false);

    private final XposedModule module;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger genCounter = new AtomicInteger(1);
    private volatile Config cfg;
    private volatile boolean subscribed;

    // View 材质反射方法缓存
    private Method mSetMaterial, mSetRegion, mClearMaterial, mSetMaterialAlpha,
            mSetMaterialFps, mSetGlassCustom, mSetInnerLight, mSetCustom13;

    // ContainerAnimatorCommon 反射缓存
    private Field fBlurVisible, fPaint, fMainCapsule, fSubCapsule, fCapSub, fContainer;
    private Field fSmallLight, fBigLight, fStroke, fDrawStickyPart, fStickyPath, fExpandFraction;
    private Method mSysNeedBlur, mNeedUseBlurScene, mUpdateBlur;
    private volatile Method mGetDisplayRect, mGetDisplayRadius;

    // 按实例状态机与容器索引
    private final Map<Object, Holder> holders = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<View, Holder> holderByContainer = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<View, Integer> viewAppliedGen = Collections.synchronizedMap(new WeakHashMap<>());

    // 充电 PAG RenderEffect 备份与全局激活标记（仅 :island 进程）
    private RenderEffect unblackFx;
    private final Map<View, RenderEffect> theirFx = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<View, Boolean> globalKeyedPags = Collections.synchronizedMap(new WeakHashMap<>());

    // 双胶囊黏连桥与 ColorOS 17 展开大卡叠加层复用绘制对象（仅主线程 drawBounds 使用，零每帧分配）
    private final Paint stickyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path stickyClip = new Path();
    private final int[] veilColorsScratch = new int[5];
    private final int[] glowColorsScratch = new int[4];
    private final int[] coreColorsScratch = new int[4];
    private final Matrix glowCoreMatrix = new Matrix();

    // 莫奈取色懒初始化复用缓冲与 O(1) 身份缓存（仅主线程使用）
    private Bitmap sampleBmp;
    private Canvas sampleCanvas;
    private int[] samplePixels;
    private float[] hsvScratch;
    private float[] hueBuckets;
    private float[] hueSumCos;
    private float[] hueSumSin;
    private float[] hueSumS;
    private float[] hueSumV;
    private Rect sampleSavedBounds;
    private Rect sampleSrcRect;
    private Rect sampleDstRect;
    private Paint sampleBmpPaint;
    private final WeakHashMap<Object, MonetCacheEntry> monetColorCache = new WeakHashMap<>();
    private final MonetScanCandidate scanCand = new MonetScanCandidate();
    private final Rect scanTmpRect = new Rect();
    private final int[] extractOutRgb = new int[2];

    // 亮背景自动反相（默认关闭，开启时按需激活）
    private CompositionSamplingListener sampler;
    private View samplerHost;
    private final View.OnAttachStateChangeListener samplerDetach = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View v) {}
        @Override public void onViewDetachedFromWindow(View v) {
            if (v == samplerHost) stopSampler();
        }
    };
    private final int[] sampleLoc = new int[2];
    private final Rect wantRect = new Rect();
    private final Rect sampleRect = new Rect();
    private volatile Method mGetSurfaceControl;
    private long lastSampleReg;
    private volatile boolean lightBg;
    private boolean invertBroken;
    private Paint invertPaint;
    private final Map<Integer, String> idNames = new HashMap<>();

    // 诊断日志限流
    private volatile String forceWhy = "";
    private String lastDiag;
    private long diagWindow;
    private int diagCount;

    private final Runnable reapplyTask = this::reapplyAll;
    private final Runnable teardownTask = this::teardownAll;
    private final Runnable activateTask = this::activateAll;

    /** 不可变配置快照：一次读取、无锁消费。 */
    private static final class Config {
        final int gen;
        final boolean on;
        final float transparency;
        final float bgOpacity;
        final float blur;
        final float sat;
        final float refr;
        final float refrR;
        final float light;
        final int lightW;
        final int fps;
        final boolean autoInvert;
        final boolean adaptive;
        final boolean monet;
        final boolean debug;

        Config(int gen, boolean on, float transparency, float blur, float sat,
               float refr, float refrR, float light, int lightW, int fps,
               boolean autoInvert, boolean adaptive, boolean monet, boolean debug) {
            this.gen = gen;
            this.on = on;
            this.transparency = transparency;
            this.bgOpacity = Math.max(0f, Math.min(1f, 1f - transparency / 100f));
            this.blur = blur;
            this.sat = sat;
            this.refr = refr;
            this.refrR = refrR;
            this.light = light;
            this.lightW = lightW;
            this.fps = fps;
            this.autoInvert = autoInvert;
            this.adaptive = adaptive;
            this.monet = monet;
            this.debug = debug;
        }
    }

    /** 莫奈取色缓存条目（按 Bitmap/Drawable 弱引用缓存，零重复采样）。 */
    private static final class MonetCacheEntry {
        final int genOrLevel;
        final boolean useSrcRect;
        final int srcL, srcT, srcR, srcB;
        final int maskRgb;
        final int brightRgb;

        MonetCacheEntry(int genOrLevel, boolean useSrcRect, int srcL, int srcT, int srcR, int srcB,
                        int maskRgb, int brightRgb) {
            this.genOrLevel = genOrLevel;
            this.useSrcRect = useSrcRect;
            this.srcL = srcL;
            this.srcT = srcT;
            this.srcR = srcR;
            this.srcB = srcB;
            this.maskRgb = maskRgb;
            this.brightRgb = brightRgb;
        }
    }

    /** 莫奈子树扫描复用候选槽（零每帧分配）。 */
    private static final class MonetScanCandidate {
        int priority;
        int area;
        Bitmap bitmap;
        Drawable drawable;
        final Rect srcRect = new Rect();
        boolean useSrcRect;

        void reset() {
            priority = 0;
            area = 0;
            bitmap = null;
            drawable = null;
            useSrcRect = false;
            srcRect.setEmpty();
        }
    }

    /** 每个 ContainerAnimatorCommon 实例对应的独立状态机与备份集。 */
    private static final class Holder {
        WeakReference<Object> animRef = new WeakReference<>(null);
        WeakReference<View> containerRef = new WeakReference<>(null);
        GlassPaint glassPaint;
        boolean dot;
        boolean materialActive;
        int appliedGen = -1;

        final RectF lastMainRegion = new RectF();
        float lastMainRadius = -1f;

        // 动态材质同步缓存（零开销死区过滤，绝不逐帧调 setMaterial(0, 2)）
        int lastDynamicGen = -1;
        int lastQExpand = -1;
        int lastAppliedMask2Rgb = -1;
        float lastAppliedMask2Op = -1f;
        int lastAppliedStrokeRgb = -1;
        boolean lastDynamicLightBg;

        // ColorOS 17 大卡上黑下透渐变与底部凝光弧光 Shader 缓存
        Paint veilPaint;
        float veilTop = Float.NaN;
        float veilBottom = Float.NaN;
        int veilAlphaKey = -1;

        Paint bottomGlowPaint;
        float glowTop = Float.NaN;
        float glowBottom = Float.NaN;
        int glowRgbKey = -1;
        int glowAlphaKey = -1;

        Paint bottomCorePaint;
        float coreCx = Float.NaN;
        float coreCy = Float.NaN;
        float coreRadius = Float.NaN;
        int coreRgbKey = -1;
        int coreAlphaKey = -1;

        // 莫奈取色光晕与 280ms 平滑过渡状态
        int curMonetMaskRgb;
        int curMonetBrightRgb;
        float curMonetWeight;
        int fromMonetMaskRgb;
        int toMonetMaskRgb;
        int fromMonetBrightRgb;
        int toMonetBrightRgb;
        float fromMonetWeight;
        float toMonetWeight;
        long monetAnimStartMs;
        boolean monetAnimating;
        long lastMonetTickMs;
        boolean monetRescanPending;
        long lastMonetScanMs;
        long lastMonetRescanDoneMs;
        int lastMonetScanQExpand = -1;
        WeakReference<Bitmap> lastMonetBmpRef = new WeakReference<>(null);
        int lastMonetBmpGen = -1;
        final Rect lastMonetSrcRect = new Rect();
        boolean lastMonetUseSrcRect;
        WeakReference<Drawable> lastMonetDrawableRef = new WeakReference<>(null);
        int lastMonetDrawableLevel = -1;
        boolean lastMonetHadSource;
        Runnable monetTick;
        Runnable monetRescan;

        WeakReference<View> subGlassRef = new WeakReference<>(null);
        int subAppliedGen = -1;
        final RectF lastSubRegion = new RectF();
        float lastSubRadius = -1f;
        float lastSubAlpha = -1f;
        final RectF lastSubCapsuleRect = new RectF();
        float lastSubCapsuleRadius = 0f;

        Integer savedStrokeColor;
        final WeakHashMap<View, Drawable> hiddenBgs = new WeakHashMap<>();
        final WeakHashMap<View, Float> hiddenLights = new WeakHashMap<>();
        final WeakHashMap<View, Boolean> pagViews = new WeakHashMap<>();
        final WeakHashMap<View, Boolean> keyedPags = new WeakHashMap<>();
        final WeakHashMap<View, Integer> invertedViews = new WeakHashMap<>();

        long lastReviveMs;
        long lastBgScanMs;
        long lastPagScanMs;
        long lastTextScanMs;

        void resetDynamicMaterialCache() {
            lastDynamicGen = -1;
            lastQExpand = -1;
            lastAppliedMask2Rgb = -1;
            lastAppliedMask2Op = -1f;
            lastAppliedStrokeRgb = -1;
        }

        void clearOverlayCache() {
            if (veilPaint != null) veilPaint.setShader(null);
            veilTop = Float.NaN;
            veilBottom = Float.NaN;
            veilAlphaKey = -1;
            if (bottomGlowPaint != null) bottomGlowPaint.setShader(null);
            glowTop = Float.NaN;
            glowBottom = Float.NaN;
            glowRgbKey = -1;
            glowAlphaKey = -1;
            if (bottomCorePaint != null) bottomCorePaint.setShader(null);
            coreCx = Float.NaN;
            coreCy = Float.NaN;
            coreRadius = Float.NaN;
            coreRgbKey = -1;
            coreAlphaKey = -1;
        }

        void clearMonetSourceCache() {
            lastMonetBmpRef = new WeakReference<>(null);
            lastMonetBmpGen = -1;
            lastMonetSrcRect.setEmpty();
            lastMonetUseSrcRect = false;
            lastMonetDrawableRef = new WeakReference<>(null);
            lastMonetDrawableLevel = -1;
            lastMonetHadSource = false;
            lastMonetScanMs = 0L;
            lastMonetScanQExpand = -1;
        }
    }

    /**
     * 替换 ContainerAnimatorCommon.mPaint：玻璃可见且非圆点时画透明让下层材质透出；
     * 记住原版最近设置的 color / shader，在进入圆点态或关闭液态玻璃时 100% 无损还原。
     */
    private static final class GlassPaint extends Paint {
        private final IslandGlass owner;
        private final Object animator;
        private final Holder holder;
        private int origColor;
        private Shader origShader;

        GlassPaint(Paint src, Object animator, Holder holder, IslandGlass owner) {
            super(src);
            this.owner = owner;
            this.animator = animator;
            this.holder = holder;
            this.origColor = src.getColor();
            this.origShader = src.getShader();
        }

        private boolean active() {
            if (owner == null || animator == null || holder == null) return false;
            if (holder.dot || !owner.cfg.on) return false;
            return owner.readBlurVisible(animator);
        }

        void syncState() {
            if (active()) {
                super.setColor(Color.TRANSPARENT);
                super.setShader(null);
            } else {
                super.setColor(origColor);
                super.setShader(origShader);
            }
        }

        @Override
        public void setColor(int color) {
            origColor = color;
            super.setColor(active() ? Color.TRANSPARENT : color);
        }

        @Override
        public void setARGB(int a, int r, int g, int b) {
            setColor(Color.argb(a, r, g, b));
        }

        @Override
        public void setAlpha(int a) {
            origColor = (origColor & 0x00FFFFFF) | ((a & 0xFF) << 24);
            super.setAlpha(active() ? 0 : a);
        }

        @Override
        public Shader setShader(Shader shader) {
            origShader = shader;
            if (active()) {
                super.setColor(Color.TRANSPARENT);
                return super.setShader(null);
            }
            return super.setShader(shader);
        }
    }

    IslandGlass(XposedModule module) {
        this.module = module;
        this.stickyPaint.setStyle(Paint.Style.FILL);
        this.cfg = readConfig(genCounter.get());
    }

    /** 安装 :island 进程 View 层 Hook（材质拦截、圆点清材质区、PAG RenderEffect 拦截）。 */
    void install() throws Throwable {
        ensureSubscribed();

        mSetMaterial = View.class.getMethod("setMaterial", int.class, int.class);
        mSetRegion = optViewMethod("setMaterialRegion", RectF.class, float.class);
        mClearMaterial = optViewMethod("clearMaterial");
        mSetMaterialAlpha = optViewMethod("setMaterialAlpha", float.class);
        mSetMaterialFps = optViewMethod("setMaterialFPS", int.class);
        mSetGlassCustom = optViewMethod("setGlassEffectCustomized", float.class, float.class);
        mSetInnerLight = optViewMethod("setGlassEffectInnerStrokeLight",
                int.class, float.class, float.class, float.class, float.class, int.class, float.class);
        for (Method m : View.class.getMethods()) {
            if (m.getName().equals("setMaterialCustomized") && m.getParameterCount() == 13) {
                mSetCustom13 = m;
                break;
            }
        }

        // 1. 拦截 View.setMaterialForce（仅限原子岛容器），避免原生先切 style=0,ct=0 窗口模糊
        int forceCount = 0;
        for (Method m : View.class.getDeclaredMethods()) {
            if (!"setMaterialForce".equals(m.getName())) continue;
            int pc = m.getParameterCount();
            if (pc != 2 && pc != 3) continue;
            Class<?>[] ps = m.getParameterTypes();
            if (ps[0] != int.class || ps[1] != int.class) continue;
            final Class<?> ret = m.getReturnType();
            module.hook(m).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                Object self = chain.getThisObject();
                Config c = cfg;
                if (!c.on || IN_APPLY.get() || !(self instanceof View) || !isContainer(self.getClass())) {
                    return chain.proceed();
                }
                View v = (View) self;
                if (applyMainMaterial(v, c)) {
                    return ret == boolean.class ? Boolean.TRUE : null;
                }
                return chain.proceed();
            });
            forceCount++;
        }

        // 2. 拦截 View.setMaterialCustomized(10 参)（仅限原子岛容器）
        Method custom10 = optViewMethod("setMaterialCustomized",
                float.class, float.class, int.class, float.class, int.class,
                int.class, float.class, int.class, float.class, int.class);
        if (custom10 != null) {
            final Class<?> ret = custom10.getReturnType();
            module.hook(custom10).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                Object self = chain.getThisObject();
                Config c = cfg;
                if (!c.on || IN_APPLY.get() || !(self instanceof View) || !isContainer(self.getClass())) {
                    return chain.proceed();
                }
                View v = (View) self;
                Integer applied = viewAppliedGen.get(v);
                if (applied != null && applied == c.gen) {
                    // setMaterialForce 刚已套用同代方案 3 材质，吞掉原版 10 参覆写
                    return ret == boolean.class ? Boolean.TRUE : null;
                }
                if (applyMainMaterial(v, c)) {
                    return ret == boolean.class ? Boolean.TRUE : null;
                }
                return chain.proceed();
            });
        }

        // 3. 跟踪 View.clearMaterial()（仅限原子岛容器），清空状态标记
        if (mClearMaterial != null) {
            module.hook(mClearMaterial).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                Object self = chain.getThisObject();
                if (!IN_APPLY.get() && self instanceof View && isContainer(self.getClass())) {
                    View v = (View) self;
                    viewAppliedGen.remove(v);
                    Holder h = holderByContainer.get(v);
                    if (h != null) {
                        h.materialActive = false;
                        h.appliedGen = -1;
                        h.lastMainRadius = -1f;
                        h.lastMainRegion.setEmpty();
                        h.resetDynamicMaterialCache();
                    }
                }
                return chain.proceed();
            });
        }

        // 4. 摄像头小圆点态清空材质区域，防止截图/录屏露出小玻璃球
        if (mSetRegion != null) {
            module.hook(mSetRegion).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                Object self = chain.getThisObject();
                Config c = cfg;
                if (!c.on || !(self instanceof View) || !isContainer(self.getClass())) {
                    return chain.proceed();
                }
                Object a0 = chain.getArg(0);
                if (a0 instanceof RectF && isDot((RectF) a0)) {
                    if (c.debug) diag("region dot -> empty " + ((RectF) a0).toShortString());
                    return chain.proceed(new Object[]{new RectF(), 0f});
                }
                return chain.proceed();
            });
        }

        // 5. 仅在 :island 进程拦截 View.setRenderEffect，只对原子岛内 PAGView 备份/串联原效果
        Method setFx = optViewMethod("setRenderEffect", RenderEffect.class);
        if (setFx != null) {
            module.hook(setFx).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                if (SELF_FX.get()) return chain.proceed();
                Object self = chain.getThisObject();
                if (!(self instanceof View)) return chain.proceed();
                View v = (View) self;
                if (!isPagView(v) && !globalKeyedPags.containsKey(v) && !theirFx.containsKey(v)) {
                    return chain.proceed();
                }
                RenderEffect e = (RenderEffect) chain.getArg(0);
                if (e == null) theirFx.remove(v);
                else theirFx.put(v, e);
                if (cfg.on && globalKeyedPags.containsKey(v)) {
                    return chain.proceed(new Object[]{composedFx(v)});
                }
                return chain.proceed();
            });
        }

        info("island glass view hooks installed (on=" + cfg.on
                + " force=" + forceCount + " custom13=" + (mSetCustom13 != null) + ")");
    }

    /** 插件 ClassLoader 就绪后安装 ContainerAnimatorCommon 相关 Hook。 */
    void onPluginLoader(ClassLoader cl) throws Throwable {
        ensureSubscribed();

        Class<?> cac = Class.forName(ANIMATOR, false, cl);
        fBlurVisible = findField(cac, "mBlurVisible");
        fPaint = findField(cac, "mPaint");
        fMainCapsule = findField(cac, "mMainCapsule");
        fSubCapsule = findField(cac, "mSubCapsule");
        fCapSub = findField(cac, "mCapContentSub");
        fContainer = findField(cac, "mContainer");
        fSmallLight = findField(cac, "smallEffectLightView");
        fBigLight = findField(cac, "bigEffectLightView");
        fStroke = findField(cac, "mStrokePaint");
        fDrawStickyPart = findField(cac, "mDrawStickyPart");
        fStickyPath = findField(cac, "mStickyPath");
        fExpandFraction = findField(cac, "mExpandFraction");
        mSysNeedBlur = findMethod(cac, "isSystemNeedEnableBlur");
        mNeedUseBlurScene = findMethod(cac, "needUseBlurScene");
        mUpdateBlur = findMethod(cac, "updateBlurAppearance", boolean.class);

        if (fBlurVisible == null || fPaint == null || fMainCapsule == null || mUpdateBlur == null) {
            warn("ContainerAnimatorCommon fields missing, island glass disabled", null);
            return;
        }

        // 1. 构造器：登记 Holder 并包装 mPaint
        for (Constructor<?> k : cac.getDeclaredConstructors()) {
            module.hook(k).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    ensureHolder(chain.getThisObject());
                } catch (Throwable t) {
                    warn("init holder failed", t);
                }
                return r;
            });
        }

        // 2. updateBlurAppearance(boolean)：原子岛可见时强制启用材质（过渡动画期间亦保持玻璃）
        module.hook(mUpdateBlur).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
            Object anim = chain.getThisObject();
            Holder h = ensureHolder(anim);
            Config c = cfg;
            Object want = chain.getArg(0);
            boolean force = c.on && Boolean.FALSE.equals(want) && shouldForce(anim);
            if (c.debug) diag("updateBlurAppearance(" + want + ") force=" + force + " why=" + forceWhy);
            Object r = force ? chain.proceed(new Object[]{Boolean.TRUE}) : chain.proceed();
            if (h != null) {
                if (h.glassPaint != null) h.glassPaint.syncState();
                if (!readBlurVisible(anim)) {
                    h.materialActive = false;
                    h.lastMainRadius = -1f;
                    h.lastMainRegion.setEmpty();
                    h.resetDynamicMaterialCache();
                    cancelMonet(h, getContainer(anim, h));
                    clearSubGlass(h);
                }
            }
            return r;
        });

        // 3. drawBounds(Canvas)：圆点检测、描边压制、主/副材质区同步、动态分层与莫奈光晕、上黑下透与底弧光、音乐/光效/PAG/卡滞/反相
        Method db = cac.getDeclaredMethod("drawBounds", Canvas.class);
        module.hook(db).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
            Object anim = chain.getThisObject();
            Config c = cfg;
            if (!c.on) return chain.proceed();
            Holder h = ensureHolder(anim);
            if (h == null) return chain.proceed();

            updateDot(anim, h, c);
            boolean blur = readBlurVisible(anim);
            boolean glassActive = blur && !h.dot;
            updateStroke(anim, h, glassActive, c);
            syncRegion(anim, h, blur, c);

            float expandF = 0f;
            View container = getContainer(anim, h);
            if (glassActive) {
                expandF = c.adaptive ? readExpandFraction(anim, h) : 0f;
                if (container != null && h.materialActive) {
                    syncDynamicMaterial(anim, container, h, c, false);
                }
            } else {
                cancelMonet(h, container);
            }

            Object r = chain.proceed();

            if (glassActive && chain.getArg(0) instanceof Canvas) {
                Canvas canvas = (Canvas) chain.getArg(0);
                drawStickyBridge(anim, h, canvas, c);
                if (c.adaptive) {
                    drawColorOsOverlays(h, canvas, c, expandF);
                }
            }
            if (glassActive) {
                updateMonet(anim, container, h, c);
            }
            fixOpaqueBackgrounds(anim, h, glassActive, c);
            fixEffectLights(anim, h, glassActive, c);
            fixLumaKey(anim, h, glassActive, c);
            reviveStuckBlur(anim, h, blur, c);
            updateTextInvert(anim, h, glassActive, c);
            return r;
        });

        info("island glass plugin hooks installed (transparency=" + cfg.transparency
                + "% blur=" + cfg.blur + " sat=" + cfg.sat
                + " refr=" + cfg.refr + "/" + cfg.refrR
                + " light=" + cfg.light + "/" + cfg.lightW
                + " adaptive=" + cfg.adaptive + " monet=" + cfg.monet
                + " sticky=" + (fDrawStickyPart != null && fStickyPath != null) + ")");
    }

    // ==================== 配置与无重启热生效 ====================

    private void ensureSubscribed() {
        if (subscribed) return;
        subscribed = true;
        Conf.subscribe(this::onConfChanged);
    }

    private void onConfChanged(String key) {
        if (key == null || !key.startsWith("island_glass")) return;
        Config prev = cfg;
        if ("island_glass_debug".equals(key)) {
            cfg = readConfig(prev.gen);
            return;
        }
        int nextGen = genCounter.incrementAndGet();
        Config next = readConfig(nextGen);
        cfg = next;

        if (prev.on != next.on) {
            info("island glass master switch -> " + next.on + " (hot switch, no restart)");
            mainHandler.removeCallbacks(reapplyTask);
            mainHandler.removeCallbacks(teardownTask);
            mainHandler.removeCallbacks(activateTask);
            mainHandler.post(next.on ? activateTask : teardownTask);
            return;
        }
        if (next.on) {
            mainHandler.removeCallbacks(reapplyTask);
            mainHandler.post(reapplyTask);
        }
    }

    private Config readConfig(int gen) {
        boolean on = !"0".equals(Conf.get(PROP_ON, "1").trim());
        float transparency = clamp(parseFloat(PROP_TRANSPARENCY, 68f), 0f, 100f);
        float blur = clamp(parseFloat(PROP_BLUR, 0.11f), 0f, 0.30f);
        float sat = clamp(parseFloat(PROP_SAT, 38f), 0f, 100f);
        float rawRefr = parseFloat(PROP_REFR, 55f);
        float refr = clamp(rawRefr < 0f ? 55f : rawRefr, 0f, 300f);
        float rawRefrR = parseFloat(PROP_REFR_R, 22f);
        float refrR = clamp(rawRefrR < 0f ? 22f : rawRefrR, 0f, 120f);
        float light = clamp(parseFloat(PROP_LIGHT, 0.14f), 0f, 1.0f);
        int lightW = Math.max(0, Math.min(8, Math.round(parseFloat(PROP_LIGHT_W, 5f))));
        int fps = parseInt(PROP_FPS, 0);
        boolean autoInvert = "1".equals(Conf.get(PROP_AUTO_INVERT, "0").trim());
        boolean adaptive = !"0".equals(Conf.get(PROP_ADAPTIVE, "1").trim());
        boolean monet = !"0".equals(Conf.get(PROP_MONET, "1").trim());
        boolean debug = "1".equals(Conf.get(PROP_DEBUG, "0").trim());
        return new Config(gen, on, transparency, blur, sat, refr, refrR, light, lightW, fps,
                autoInvert, adaptive, monet, debug);
    }

    /** 参数变化时原地重刷主/副胶囊材质（零拆建、零闪烁）。 */
    private void reapplyAll() {
        Config c = cfg;
        if (!c.on) return;
        if (!c.autoInvert) {
            stopSampler();
        }
        List<Map.Entry<Object, Holder>> snap = snapshotHolders();
        int updated = 0;
        for (Map.Entry<Object, Holder> e : snap) {
            Object anim = e.getKey();
            Holder h = e.getValue();
            if (anim == null || h == null) continue;
            View container = getContainer(anim, h);
            if (!c.autoInvert) {
                restoreInvert(h, container);
            }
            if (!c.adaptive) {
                h.clearOverlayCache();
            }
            if (!c.monet) {
                cancelMonet(h, container);
            } else {
                h.lastMonetScanMs = 0L;
            }
            if (container == null) continue;
            if (!readBlurVisible(anim) || h.dot) continue;
            if (h.materialActive) {
                applyStaticMaterialParams(container, c);
                syncDynamicMaterial(anim, container, h, c, true);
                h.appliedGen = c.gen;
                viewAppliedGen.put(container, c.gen);
            } else if (applyMainMaterial(container, c)) {
                h.materialActive = true;
                h.appliedGen = c.gen;
            }
            View sub = h.subGlassRef.get();
            if (sub != null) {
                applyStaticMaterialParams(sub, c);
                applyNeutralCapsuleDynamicParams(sub, c);
                h.subAppliedGen = c.gen;
                sub.invalidate();
            }
            container.invalidate();
            updated++;
        }
        if (c.debug) {
            diag("live reapply x" + updated + " opacity=" + c.bgOpacity
                    + " blur=" + c.blur + " adaptive=" + c.adaptive + " monet=" + c.monet);
        }
    }

    /** 总开关 开 -> 关：100% 无损还原全部被修改的视图状态并交还原生材质管线，绝不杀进程。 */
    private void teardownAll() {
        stopSampler();
        List<Map.Entry<Object, Holder>> snap = snapshotHolders();
        for (Map.Entry<Object, Holder> e : snap) {
            Object anim = e.getKey();
            Holder h = e.getValue();
            if (anim == null || h == null) continue;
            teardownHolder(anim, h);
        }
        info("island glass torn down cleanly x" + snap.size());
    }

    private void teardownHolder(Object anim, Holder h) {
        View container = getContainer(anim, h);
        cancelMonet(h, container);
        h.clearOverlayCache();
        h.resetDynamicMaterialCache();
        clearSubGlass(h);
        restoreStroke(anim, h);
        restoreOpaqueBackgrounds(h);
        restoreEffectLights(h);
        restoreLumaKey(h);
        restoreInvert(h, container);

        h.dot = false;
        h.materialActive = false;
        h.appliedGen = -1;
        h.lastMainRadius = -1f;
        h.lastMainRegion.setEmpty();
        if (container != null) {
            viewAppliedGen.remove(container);
            invokeClearMaterial(container);
        }
        if (h.glassPaint != null) {
            h.glassPaint.syncState();
        }
        try {
            if (fBlurVisible != null) fBlurVisible.setBoolean(anim, false);
            if (mUpdateBlur != null) {
                boolean nativeBlur = shouldNativeBlur(anim);
                mUpdateBlur.invoke(anim, nativeBlur);
            }
        } catch (Throwable t) {
            warn("teardown updateBlurAppearance failed", t);
        }
        if (h.glassPaint != null) {
            h.glassPaint.syncState();
        }
        if (container != null) {
            container.invalidate();
        }
    }

    /** 总开关 关 -> 开：对当前可见原子岛原地激活方案 3 液态玻璃。 */
    private void activateAll() {
        Config c = cfg;
        if (!c.on) return;
        List<Map.Entry<Object, Holder>> snap = snapshotHolders();
        int activated = 0;
        for (Map.Entry<Object, Holder> e : snap) {
            Object anim = e.getKey();
            Holder h = e.getValue();
            if (anim == null || h == null) continue;
            View container = getContainer(anim, h);
            if (container == null) continue;
            h.materialActive = false;
            h.appliedGen = -1;
            h.lastMainRadius = -1f;
            h.lastMainRegion.setEmpty();
            h.resetDynamicMaterialCache();
            h.clearOverlayCache();
            h.clearMonetSourceCache();
            viewAppliedGen.remove(container);
            if (!shouldForce(anim)) continue;
            try {
                if (fBlurVisible != null) fBlurVisible.setBoolean(anim, false);
                if (mUpdateBlur != null) mUpdateBlur.invoke(anim, true);
                if (h.glassPaint != null) h.glassPaint.syncState();
                container.invalidate();
                activated++;
            } catch (Throwable t) {
                warn("activate island glass failed", t);
            }
        }
        info("island glass activated x" + activated + "/" + snap.size());
    }

    /** 判定原生管线在当前状态下是否本应启用窗口模糊（仅非音乐展开大卡为 true）。 */
    private boolean shouldNativeBlur(Object anim) {
        try {
            Object cap = fMainCapsule.get(anim);
            if (cap == null) return false;
            ensureCapsuleMethods(cap);
            RectF r = (RectF) mGetDisplayRect.invoke(cap);
            if (r == null || r.height() <= SMALL_MAX_H) return false;
            if (mSysNeedBlur != null && !Boolean.TRUE.equals(mSysNeedBlur.invoke(anim))) return false;
            if (mNeedUseBlurScene != null && !Boolean.TRUE.equals(mNeedUseBlurScene.invoke(anim))) return false;
            if (fExpandFraction != null && fExpandFraction.getFloat(anim) < 0.3f) return false;
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private List<Map.Entry<Object, Holder>> snapshotHolders() {
        synchronized (holders) {
            return new ArrayList<>(holders.entrySet());
        }
    }

    // ==================== 方案 3 统一材质管线（ColorOS 17 动态分层 + 莫奈双通道） ====================

    private static float capsuleBgOpacity(Config c) {
        float t = c.adaptive ? c.transparency * 0.24f : c.transparency;
        return clamp(1f - t / 100f, 0f, 1f);
    }

    private static int quantizeExpand(float f) {
        if (f <= 0.01f) return 0;
        if (f >= 0.99f) return 20;
        return Math.round(f * 20f);
    }

    private float readExpandFraction(Object anim, Holder h) {
        if (fExpandFraction != null && anim != null) {
            try {
                float raw = fExpandFraction.getFloat(anim);
                if (Float.isFinite(raw)) {
                    return clamp(raw, 0f, 1f);
                }
            } catch (Throwable ignored) {
            }
        }
        if (h != null && !h.lastMainRegion.isEmpty()) {
            return clamp((h.lastMainRegion.height() - SMALL_MAX_H) / 140f, 0f, 1f);
        }
        return 0f;
    }

    private boolean applyMainMaterial(View v, Config c) {
        if (v == null || mSetMaterial == null) return false;
        Holder h = holderByContainer.get(v);
        Object anim = h == null ? null : h.animRef.get();
        boolean prev = IN_APPLY.get();
        IN_APPLY.set(true);
        try {
            Object ok = mSetMaterial.invoke(v, 0, CT_BACKDROP);
            if (!Boolean.TRUE.equals(ok)) {
                warn("setMaterial(0, 2) returned " + ok, null);
                viewAppliedGen.remove(v);
                if (h != null) {
                    h.materialActive = false;
                    h.appliedGen = -1;
                    h.resetDynamicMaterialCache();
                }
                return false;
            }
            applyStaticMaterialParams(v, c);
            syncDynamicMaterial(anim, v, h, c, true);
        } catch (Throwable t) {
            warn("applyMainMaterial failed", t);
            viewAppliedGen.remove(v);
            if (h != null) {
                h.materialActive = false;
                h.appliedGen = -1;
                h.resetDynamicMaterialCache();
            }
            return false;
        } finally {
            IN_APPLY.set(prev);
        }
        viewAppliedGen.put(v, c.gen);
        if (h != null) {
            h.materialActive = true;
            h.appliedGen = c.gen;
            h.lastMainRadius = -1f;
        }
        return true;
    }

    /** 副胶囊独立材质入口：固定按 f=0 中性态应用，与小胶囊黑底无缝统一、绝不串染主岛莫奈色。 */
    private boolean applySubMaterial(View v, Config c) {
        if (v == null || mSetMaterial == null) return false;
        boolean prev = IN_APPLY.get();
        IN_APPLY.set(true);
        try {
            Object ok = mSetMaterial.invoke(v, 0, CT_BACKDROP);
            if (!Boolean.TRUE.equals(ok)) {
                warn("setMaterial(0, 2) sub returned " + ok, null);
                return false;
            }
            applyStaticMaterialParams(v, c);
            applyNeutralCapsuleDynamicParams(v, c);
            return true;
        } catch (Throwable t) {
            warn("applySubMaterial failed", t);
            return false;
        } finally {
            IN_APPLY.set(prev);
        }
    }

    /** 静态材质参数（仅刷新率），只在建材质和配置热刷新时调用。 */
    private void applyStaticMaterialParams(View v, Config c) {
        if (v == null || mSetMaterialFps == null) return;
        boolean prev = IN_APPLY.get();
        IN_APPLY.set(true);
        try {
            mSetMaterialFps.invoke(v, resolveFps(v, c.fps));
        } catch (Throwable t) {
            warn("setMaterialFPS failed", t);
        } finally {
            IN_APPLY.set(prev);
        }
    }

    /** 副胶囊中性动态参数（f=0、无莫奈染色）。 */
    private void applyNeutralCapsuleDynamicParams(View v, Config c) {
        if (v == null) return;
        float bgOp = capsuleBgOpacity(c);
        float light = c.adaptive ? c.light * 0.65f : c.light;
        boolean prev = IN_APPLY.get();
        IN_APPLY.set(true);
        try {
            if (mSetGlassCustom != null) {
                try {
                    mSetGlassCustom.invoke(v, c.refr, c.refrR);
                } catch (Throwable t) {
                    warn("setGlassEffectCustomized sub failed", t);
                }
            }
            if (mSetInnerLight != null) {
                try {
                    mSetInnerLight.invoke(v, 0xFFFFFFFF, light, 0f, -1f, -1f, c.lightW, LIGHT_SAT);
                } catch (Throwable t) {
                    warn("setGlassEffectInnerStrokeLight sub failed", t);
                }
            }
            if (mSetCustom13 != null) {
                try {
                    mSetCustom13.invoke(v,
                            c.blur, c.sat,
                            0xFF000000, bgOp, 0,
                            0x000000, 0f, 0,
                            0xFFFFFF, 0f, 0,
                            1.0f, 0);
                } catch (Throwable t) {
                    warn("setMaterialCustomized/13 sub failed", t);
                }
            }
        } finally {
            IN_APPLY.set(prev);
        }
    }

    /**
     * 主容器原地动态材质同步（零 setMaterial 重建开销）：
     * 根据量化展开度 qExpand (0..20) 与当前莫奈态按需更新折射、高光彩边与 Mask_1/Mask_2，无变化时 O(1) 返回。
     */
    private void syncDynamicMaterial(Object anim, View container, Holder h, Config c, boolean force) {
        if (container == null || c == null) return;
        float rawF = c.adaptive ? readExpandFraction(anim, h) : 0f;
        int qExpand = c.adaptive ? quantizeExpand(rawF) : 0;
        float qf = qExpand / 20f;

        float effOpacity;
        float effBlur;
        float effSat;
        float effRefr;
        float effRefrR;
        float effLight;
        if (c.adaptive) {
            float effTransparency = c.transparency * (0.24f + 0.76f * qf);
            effOpacity = clamp(1f - effTransparency / 100f, 0f, 1f);
            effBlur = Math.min(0.30f, c.blur * (1f + 0.14f * qf));
            effSat = Math.min(100f, c.sat * (1f + 0.10f * qf));
            effRefr = c.refr * (1f - 0.15f * qf);
            effRefrR = Math.min(120f, c.refrR * (1f + 0.15f * qf));
            effLight = c.light * (0.65f + 0.05f * qf);
        } else {
            effOpacity = c.bgOpacity;
            effBlur = c.blur;
            effSat = c.sat;
            effRefr = c.refr;
            effRefrR = c.refrR;
            effLight = c.light;
        }

        boolean curLightBg = c.autoInvert && lightBg;
        int mask2Rgb = 0;
        int mask2Color = 0x000000;
        float mask2Op = 0f;
        int strokeRgb = 0xFFFFFF;
        if (c.monet && h != null && h.curMonetWeight > 0.004f && h.curMonetMaskRgb != 0) {
            float baseOp = c.adaptive ? (0.08f + 0.08f * qf) : 0.11f;
            if (curLightBg) baseOp *= 0.6f;
            float op = baseOp * h.curMonetWeight;
            if (op > 0.004f) {
                mask2Op = op;
                mask2Rgb = h.curMonetMaskRgb & 0x00FFFFFF;
                mask2Color = 0xFF000000 | mask2Rgb;
            }
            if (h.curMonetBrightRgb != 0) {
                strokeRgb = mixRgb(0xFFFFFF, h.curMonetBrightRgb, 0.26f * h.curMonetWeight);
            }
        }
        int strokeColor = 0xFF000000 | strokeRgb;

        boolean needGlass;
        boolean needLight;
        boolean needCustom;
        if (force || h == null) {
            needGlass = true;
            needLight = true;
            needCustom = true;
        } else {
            boolean genChanged = (h.lastDynamicGen != c.gen);
            boolean expChanged = (h.lastQExpand != qExpand);
            boolean lightBgChanged = (h.lastDynamicLightBg != curLightBg);
            boolean animating = h.monetAnimating;
            int rgbTol = animating ? 4 : 1;
            float opTol = animating ? 0.008f : 0.002f;

            boolean mask2ActiveChanged = (mask2Op > 0f) != (h.lastAppliedMask2Op > 0f);
            boolean mask2ColorChanged = mask2ActiveChanged
                    || (mask2Op > 0f && !rgbClose(h.lastAppliedMask2Rgb, mask2Rgb, rgbTol));
            boolean mask2OpChanged = mask2ActiveChanged
                    || Math.abs(h.lastAppliedMask2Op - mask2Op) >= opTol;
            boolean strokeChanged = !rgbClose(h.lastAppliedStrokeRgb, strokeRgb, rgbTol);

            needGlass = genChanged || expChanged;
            needLight = genChanged || expChanged || strokeChanged;
            needCustom = genChanged || expChanged || lightBgChanged || mask2ColorChanged || mask2OpChanged;
            if (!needGlass && !needLight && !needCustom) {
                return;
            }
        }

        boolean prev = IN_APPLY.get();
        IN_APPLY.set(true);
        try {
            if (needGlass && mSetGlassCustom != null) {
                try {
                    mSetGlassCustom.invoke(container, effRefr, effRefrR);
                } catch (Throwable t) {
                    warn("setGlassEffectCustomized failed", t);
                }
            }
            if (needLight && mSetInnerLight != null) {
                try {
                    mSetInnerLight.invoke(container, strokeColor, effLight, 0f, -1f, -1f, c.lightW, LIGHT_SAT);
                } catch (Throwable t) {
                    warn("setGlassEffectInnerStrokeLight failed", t);
                }
            }
            if (needCustom && mSetCustom13 != null) {
                try {
                    mSetCustom13.invoke(container,
                            effBlur, effSat,
                            0xFF000000, effOpacity, 0,
                            mask2Color, mask2Op, 0,
                            0xFFFFFF, 0f, 0,
                            1.0f, 0);
                } catch (Throwable t) {
                    warn("setMaterialCustomized/13 failed", t);
                }
            }
        } finally {
            IN_APPLY.set(prev);
        }

        if (h != null) {
            h.lastDynamicGen = c.gen;
            h.lastQExpand = qExpand;
            h.lastDynamicLightBg = curLightBg;
            if (needLight) {
                h.lastAppliedStrokeRgb = strokeRgb;
            }
            if (needCustom) {
                h.lastAppliedMask2Rgb = mask2Op > 0f ? mask2Rgb : 0;
                h.lastAppliedMask2Op = mask2Op;
            }
        }
    }

    private static int resolveFps(View v, int prefFps) {
        int fps = prefFps;
        if (fps <= 0) {
            Display d = v.getDisplay();
            Display.Mode mode = d == null ? null : d.getMode();
            fps = mode == null ? 120 : Math.round(mode.getRefreshRate());
        }
        return Math.max(30, Math.min(144, fps));
    }

    private void invokeClearMaterial(View v) {
        if (v == null || mClearMaterial == null) return;
        boolean prev = IN_APPLY.get();
        IN_APPLY.set(true);
        try {
            mClearMaterial.invoke(v);
        } catch (Throwable ignored) {
        } finally {
            IN_APPLY.set(prev);
        }
    }

    // ==================== Holder 状态机与核心修复 ====================

    private Holder ensureHolder(Object anim) {
        if (anim == null) return null;
        Holder h = holders.get(anim);
        if (h == null) {
            h = new Holder();
            holders.put(anim, h);
        }
        if (h.animRef.get() != anim) {
            h.animRef = new WeakReference<>(anim);
        }
        View c = getContainer(anim, h);
        if (c != null) {
            holderByContainer.put(c, h);
        }
        if (h.glassPaint == null && fPaint != null) {
            try {
                Object p = fPaint.get(anim);
                if (p instanceof GlassPaint) {
                    h.glassPaint = (GlassPaint) p;
                } else if (p instanceof Paint) {
                    GlassPaint gp = new GlassPaint((Paint) p, anim, h, this);
                    fPaint.set(anim, gp);
                    h.glassPaint = gp;
                }
            } catch (Throwable t) {
                warn("wrap mPaint failed", t);
            }
        }
        return h;
    }

    private View getContainer(Object anim, Holder h) {
        View c = h.containerRef.get();
        if (c != null) return c;
        if (fContainer == null) return null;
        try {
            Object obj = fContainer.get(anim);
            if (obj instanceof View) {
                c = (View) obj;
                h.containerRef = new WeakReference<>(c);
                holderByContainer.put(c, h);
                return c;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private boolean readBlurVisible(Object anim) {
        try {
            return fBlurVisible != null && fBlurVisible.getBoolean(anim);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void ensureCapsuleMethods(Object cap) throws NoSuchMethodException {
        if (mGetDisplayRect == null) {
            mGetDisplayRect = cap.getClass().getMethod("getDisplayRect");
        }
        if (mGetDisplayRadius == null) {
            mGetDisplayRadius = cap.getClass().getMethod("getDisplayRadius");
        }
    }

    /** 原子岛可见且系统允许实时模糊时强制启用材质（过渡动画期间内建保持玻璃）。 */
    private boolean shouldForce(Object anim) {
        try {
            Object cap = fMainCapsule.get(anim);
            if (cap == null) {
                forceWhy = "noCap";
                return false;
            }
            ensureCapsuleMethods(cap);
            RectF r = (RectF) mGetDisplayRect.invoke(cap);
            if (r == null || r.width() < 2f || r.height() < 2f) {
                forceWhy = "rect=" + r;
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

    /** 胶囊缩成摄像头挖孔处的小圆点（收起胶囊高 ~112，圆点约 75x75）。 */
    private static boolean isDot(RectF r) {
        if (r == null || r.isEmpty()) return false;
        return r.height() < 104f && r.width() <= r.height() * 1.2f;
    }

    private void updateDot(Object anim, Holder h, Config c) {
        try {
            Object cap = fMainCapsule.get(anim);
            if (cap == null) return;
            ensureCapsuleMethods(cap);
            boolean d = isDot((RectF) mGetDisplayRect.invoke(cap));
            if (d != h.dot) {
                h.dot = d;
                if (h.glassPaint != null) h.glassPaint.syncState();
                if (c.debug) diag("dot=" + d);
            }
        } catch (Throwable t) {
            Log.w(TAG, "updateDot failed", t);
        }
    }

    /** 主/副胶囊材质区域逐帧同步（按 Holder 缓存几何，无变化不重复调用）。 */
    private void syncRegion(Object anim, Holder h, boolean blurVisible, Config c) {
        try {
            if (!blurVisible) {
                h.lastMainRadius = -1f;
                h.lastMainRegion.setEmpty();
                clearSubGlass(h);
                return;
            }
            Object cap = fMainCapsule.get(anim);
            View container = getContainer(anim, h);
            if (cap == null || container == null || mSetRegion == null) {
                clearSubGlass(h);
                return;
            }
            ensureCapsuleMethods(cap);
            RectF r = (RectF) mGetDisplayRect.invoke(cap);
            if (h.dot) {
                if (h.lastMainRadius != 0f || !h.lastMainRegion.isEmpty()) {
                    h.lastMainRegion.setEmpty();
                    h.lastMainRadius = 0f;
                    mSetRegion.invoke(container, new RectF(), 0f);
                }
                clearSubGlass(h);
                return;
            }
            float rad = (Float) mGetDisplayRadius.invoke(cap);
            if (r != null && r.width() >= 2f && r.height() >= 2f) {
                if (!r.equals(h.lastMainRegion) || rad != h.lastMainRadius) {
                    h.lastMainRegion.set(r);
                    h.lastMainRadius = rad;
                    mSetRegion.invoke(container, new RectF(r), rad);
                    if (c.debug) diag("syncRegion " + r.toShortString() + " r=" + rad);
                }
            }
            syncSubRegion(anim, h, r, c);
        } catch (Throwable t) {
            Log.w(TAG, "syncRegion failed", t);
        }
    }

    /** 双胶囊态下副胶囊 mCapContentSub 独立挂载同款方案 3 液态玻璃并随显隐清理。 */
    private void syncSubRegion(Object anim, Holder h, RectF mainRect, Config c) {
        try {
            if (fSubCapsule == null || fCapSub == null || !c.on || h.dot) {
                clearSubGlass(h);
                return;
            }
            Object subCap = fSubCapsule.get(anim);
            Object subObj = fCapSub.get(anim);
            if (subCap == null || !(subObj instanceof View)) {
                clearSubGlass(h);
                return;
            }
            View subView = (View) subObj;
            if (subView.getVisibility() != View.VISIBLE || subView.getWidth() < 2 || subView.getHeight() < 2) {
                clearSubGlass(h);
                return;
            }
            float alpha = subView.getAlpha();
            if (alpha < 0.02f) {
                clearSubGlass(h);
                return;
            }
            ensureCapsuleMethods(subCap);
            RectF subRect = (RectF) mGetDisplayRect.invoke(subCap);
            if (subRect == null || subRect.width() < 2f || subRect.height() < 2f) {
                clearSubGlass(h);
                return;
            }
            boolean exposed = mainRect == null
                    || subRect.left < mainRect.left - 2f
                    || subRect.right > mainRect.right + 2f;
            if (!exposed) {
                clearSubGlass(h);
                return;
            }
            float subCapRad = (Float) mGetDisplayRadius.invoke(subCap);
            h.lastSubCapsuleRect.set(subRect);
            h.lastSubCapsuleRadius = subCapRad > 0f ? subCapRad : Math.min(subRect.width(), subRect.height()) / 2f;

            View curSub = h.subGlassRef.get();
            if (curSub != subView) {
                clearSubGlass(h);
                h.lastSubCapsuleRect.set(subRect);
                h.lastSubCapsuleRadius = subCapRad > 0f ? subCapRad : Math.min(subRect.width(), subRect.height()) / 2f;
            }
            if (h.subGlassRef.get() != subView || h.subAppliedGen != c.gen) {
                subView.setWillNotDraw(false);
                if (!applySubMaterial(subView, c)) {
                    clearSubGlass(h);
                    return;
                }
                h.subGlassRef = new WeakReference<>(subView);
                h.subAppliedGen = c.gen;
                h.lastSubRadius = -1f;
                h.lastSubAlpha = -1f;
            }
            float w = subView.getWidth();
            float height = subView.getHeight();
            float rad = Math.min(w, height) / 2f;
            if (h.lastSubRegion.left != 0f || h.lastSubRegion.top != 0f
                    || h.lastSubRegion.right != w || h.lastSubRegion.bottom != height
                    || h.lastSubRadius != rad) {
                h.lastSubRegion.set(0f, 0f, w, height);
                h.lastSubRadius = rad;
                mSetRegion.invoke(subView, new RectF(0f, 0f, w, height), rad);
                if (c.debug) diag("syncSubRegion " + subRect.toShortString() + " r=" + rad);
            }
            if (mSetMaterialAlpha != null && Math.abs(alpha - h.lastSubAlpha) > 0.02f) {
                h.lastSubAlpha = alpha;
                mSetMaterialAlpha.invoke(subView, alpha);
            }
        } catch (Throwable t) {
            Log.w(TAG, "syncSubRegion failed", t);
        }
    }

    private void clearSubGlass(Holder h) {
        View v = h.subGlassRef.get();
        h.subGlassRef = new WeakReference<>(null);
        h.subAppliedGen = -1;
        h.lastSubRadius = -1f;
        h.lastSubAlpha = -1f;
        h.lastSubRegion.setEmpty();
        h.lastSubCapsuleRect.setEmpty();
        h.lastSubCapsuleRadius = 0f;
        if (v != null) {
            invokeClearMaterial(v);
        }
    }

    // ==================== 外描边与双胶囊黏连桥 ====================

    private void updateStroke(Object anim, Holder h, boolean glassActive, Config c) {
        if (fStroke == null) return;
        try {
            Object p = fStroke.get(anim);
            if (!(p instanceof Paint)) return;
            Paint sp = (Paint) p;
            if (glassActive) {
                int cur = sp.getColor();
                if (cur != Color.TRANSPARENT) {
                    h.savedStrokeColor = cur;
                    sp.setColor(Color.TRANSPARENT);
                    if (c.debug) diag("stroke suppressed (saved=#" + Integer.toHexString(cur) + ")");
                }
            } else {
                restoreStroke(anim, h);
            }
        } catch (Throwable t) {
            Log.w(TAG, "updateStroke failed", t);
        }
    }

    private void restoreStroke(Object anim, Holder h) {
        Integer saved = h.savedStrokeColor;
        if (saved == null || fStroke == null) return;
        h.savedStrokeColor = null;
        try {
            Object p = fStroke.get(anim);
            if (p instanceof Paint && ((Paint) p).getColor() != saved) {
                ((Paint) p).setColor(saved);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 双胶囊黏连过渡期（mDrawStickyPart && !mStickyPath.isEmpty()）按小胶囊基准黑底浓度补绘过渡桥，裁除主/副胶囊重叠区避免叠加变暗。 */
    private void drawStickyBridge(Object anim, Holder h, Canvas canvas, Config c) {
        float baseOp = capsuleBgOpacity(c);
        if (canvas == null || fDrawStickyPart == null || fStickyPath == null || baseOp <= 0.004f) return;
        try {
            if (!fDrawStickyPart.getBoolean(anim)) return;
            Object pathObj = fStickyPath.get(anim);
            if (!(pathObj instanceof Path)) return;
            Path sticky = (Path) pathObj;
            if (sticky.isEmpty()) return;
            int alpha = Math.max(0, Math.min(255, Math.round(baseOp * 255f)));
            if (alpha <= 0) return;

            stickyPaint.setColor(Color.argb(alpha, 0, 0, 0));
            int save = canvas.save();
            try {
                stickyClip.rewind();
                if (!h.lastMainRegion.isEmpty() && h.lastMainRadius >= 0f) {
                    stickyClip.addRoundRect(h.lastMainRegion, h.lastMainRadius, h.lastMainRadius, Path.Direction.CW);
                }
                if (!h.lastSubCapsuleRect.isEmpty() && h.lastSubCapsuleRadius >= 0f) {
                    stickyClip.addRoundRect(h.lastSubCapsuleRect, h.lastSubCapsuleRadius, h.lastSubCapsuleRadius, Path.Direction.CW);
                }
                if (!stickyClip.isEmpty()) {
                    canvas.clipOutPath(stickyClip);
                }
                canvas.drawPath(sticky, stickyPaint);
            } finally {
                canvas.restoreToCount(save);
            }
        } catch (Throwable t) {
            if (c.debug) diag("drawStickyBridge failed: " + t);
        }
    }

    // ==================== ColorOS 17 展开大卡：上黑下透渐变 + 底部宽幅云雾内泛光 ====================

    /**
     * 在 drawBounds 内（GPU 液态玻璃之上、所有子视图文字/图标之下）绘制 ColorOS 17 标志性展开大卡质感：
     *   1. 上黑下透垂直遮罩渐变：顶部 0~32% 极致纯黑吞没挖孔与标题，32~74% 丝滑融开，底 26% 零黑遮罩全透奶油玻璃；
     *   2. 两层宽幅云雾底部内泛光（纯 FILL，零矢量描边）：底部 34% 宽柔雾晕叠加贴底椭圆柔光核，饱满柔润向两侧圆角自然消淡。
     * 全部 Shader/Paint 按 Holder 缓存，几何与色彩未变化时零堆分配。
     */
    private void drawColorOsOverlays(Holder h, Canvas canvas, Config c, float f) {
        if (canvas == null || !c.adaptive || f <= 0.04f) return;
        RectF rect = h.lastMainRegion;
        float w = rect.width();
        float height = rect.height();
        if (w < 2f || height < 2f) return;
        float radius = Math.max(0f, Math.min(h.lastMainRadius, Math.min(w, height) * 0.5f));

        // 1. 上黑下透垂直遮罩渐变
        if (c.transparency > 0f) {
            float veilScale = f * Math.min(1f, c.transparency / 12f);
            int veilKey = Math.round(veilScale * 255f);
            if (veilKey > 0) {
                if (h.veilPaint == null) {
                    h.veilPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    h.veilPaint.setStyle(Paint.Style.FILL);
                }
                if (h.veilPaint.getShader() == null
                        || h.veilAlphaKey != veilKey
                        || Math.abs(h.veilTop - rect.top) > 0.5f
                        || Math.abs(h.veilBottom - rect.bottom) > 0.5f) {
                    veilColorsScratch[0] = clampAlpha(0.98f * veilScale) << 24;
                    veilColorsScratch[1] = clampAlpha(0.94f * veilScale) << 24;
                    veilColorsScratch[2] = clampAlpha(0.32f * veilScale) << 24;
                    veilColorsScratch[3] = 0x00000000;
                    veilColorsScratch[4] = 0x00000000;
                    h.veilPaint.setShader(new LinearGradient(
                            rect.left, rect.top, rect.left, rect.bottom,
                            veilColorsScratch, VEIL_STOPS, Shader.TileMode.CLAMP));
                    h.veilTop = rect.top;
                    h.veilBottom = rect.bottom;
                    h.veilAlphaKey = veilKey;
                }
                canvas.drawRoundRect(rect, radius, radius, h.veilPaint);
            }
        }

        // 2. 两层宽幅云雾底部内泛光（纯 FILL，彻底零矢量硬线）
        if (c.light > 0.004f && f > 0.05f) {
            float glowScale = clamp(c.light / 0.14f, 0f, 1.5f);
            boolean hasMonet = c.monet && h.curMonetWeight > 0.004f && h.curMonetBrightRgb != 0;
            int glowRgb = hasMonet
                    ? mixRgb(COOL_WHITE_RGB, h.curMonetBrightRgb, 0.50f * h.curMonetWeight)
                    : COOL_WHITE_RGB;

            // 2a. 底层宽柔雾晕（底部 34%，4 阶平滑 S 曲线向上羽化）
            float maxOuterGlow = clamp(0.16f * glowScale * f, 0f, 0.24f);
            int glowAlphaKey = Math.round(maxOuterGlow * 255f);
            if (glowAlphaKey > 0) {
                if (h.bottomGlowPaint == null) {
                    h.bottomGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    h.bottomGlowPaint.setStyle(Paint.Style.FILL);
                }
                float glowStartY = rect.top + height * 0.66f;
                if (h.bottomGlowPaint.getShader() == null
                        || h.glowAlphaKey != glowAlphaKey
                        || h.glowRgbKey != glowRgb
                        || Math.abs(h.glowTop - glowStartY) > 0.5f
                        || Math.abs(h.glowBottom - rect.bottom) > 0.5f) {
                    glowColorsScratch[0] = glowRgb; // alpha=0，同色防预乘发灰
                    glowColorsScratch[1] = (clampAlpha(maxOuterGlow * 0.12f) << 24) | glowRgb;
                    glowColorsScratch[2] = (clampAlpha(maxOuterGlow * 0.45f) << 24) | glowRgb;
                    glowColorsScratch[3] = (clampAlpha(maxOuterGlow) << 24) | glowRgb;
                    h.bottomGlowPaint.setShader(new LinearGradient(
                            rect.left, glowStartY, rect.left, rect.bottom,
                            glowColorsScratch, GLOW_STOPS, Shader.TileMode.CLAMP));
                    h.glowTop = glowStartY;
                    h.glowBottom = rect.bottom;
                    h.glowRgbKey = glowRgb;
                    h.glowAlphaKey = glowAlphaKey;
                }
                canvas.drawRoundRect(rect, radius, radius, h.bottomGlowPaint);
            }

            // 2b. 贴底柔光核（宽椭圆径向云雾弧光，贴合底缘向两侧圆角丝滑羽化归零）
            float maxCoreGlow = clamp(0.18f * glowScale * f, 0f, 0.26f);
            int coreAlphaKey = Math.round(maxCoreGlow * 255f);
            if (coreAlphaKey > 0) {
                if (h.bottomCorePaint == null) {
                    h.bottomCorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    h.bottomCorePaint.setStyle(Paint.Style.FILL);
                }
                float cx = rect.centerX();
                float cy = rect.bottom + height * 0.08f;
                float coreR = Math.max(w * 0.56f, height * 0.65f);
                if (h.bottomCorePaint.getShader() == null
                        || h.coreAlphaKey != coreAlphaKey
                        || h.coreRgbKey != glowRgb
                        || Math.abs(h.coreCx - cx) > 0.5f
                        || Math.abs(h.coreCy - cy) > 0.5f
                        || Math.abs(h.coreRadius - coreR) > 0.5f) {
                    coreColorsScratch[0] = (clampAlpha(maxCoreGlow) << 24) | glowRgb;
                    coreColorsScratch[1] = (clampAlpha(maxCoreGlow * 0.72f) << 24) | glowRgb;
                    coreColorsScratch[2] = (clampAlpha(maxCoreGlow * 0.24f) << 24) | glowRgb;
                    coreColorsScratch[3] = glowRgb; // alpha=0，同色防预乘发灰
                    RadialGradient rg = new RadialGradient(
                            cx, cy, coreR,
                            coreColorsScratch, CORE_STOPS, Shader.TileMode.CLAMP);
                    glowCoreMatrix.setScale(1f, 0.28f, cx, cy);
                    rg.setLocalMatrix(glowCoreMatrix);
                    h.bottomCorePaint.setShader(rg);
                    h.coreCx = cx;
                    h.coreCy = cy;
                    h.coreRadius = coreR;
                    h.coreRgbKey = glowRgb;
                    h.coreAlphaKey = coreAlphaKey;
                }
                canvas.drawRoundRect(rect, radius, radius, h.bottomCorePaint);
            }
        }
    }

    // ==================== Feature B：音乐 / 通知莫奈取色光晕（16x16 复用采样 + 280ms 缓动） ====================

    private void updateMonet(Object anim, View container, Holder h, Config c) {
        if (!c.monet) {
            cancelMonet(h, container);
            return;
        }
        if (container == null || !h.materialActive) return;

        int qExpand = quantizeExpand(readExpandFraction(anim, h));
        boolean expandEdge = (h.lastMonetScanQExpand == 0) != (qExpand == 0);
        long now = SystemClock.uptimeMillis();
        if (expandEdge || h.lastMonetScanMs == 0L || (now - h.lastMonetScanMs >= MONET_SCAN_INTERVAL_MS)) {
            h.lastMonetScanMs = now;
            h.lastMonetScanQExpand = qExpand;
            scanAndApplyMonet(anim, container, h, c);
        }

        // 静默换图补扫（260ms 防抖，自终止绝不循环）
        if (!h.monetAnimating && !h.monetRescanPending
                && (now - h.lastMonetTickMs >= 100L)
                && (now - h.lastMonetRescanDoneMs >= 300L)) {
            if (h.monetRescan == null) {
                final Holder holder = h;
                h.monetRescan = () -> {
                    holder.monetRescanPending = false;
                    holder.lastMonetRescanDoneMs = SystemClock.uptimeMillis();
                    Config curCfg = cfg;
                    if (!curCfg.on || !curCfg.monet || holder.dot || !holder.materialActive) return;
                    Object a = holder.animRef.get();
                    View cont = holder.containerRef.get();
                    if (a == null || cont == null || !cont.isAttachedToWindow() || !readBlurVisible(a)) return;
                    holder.lastMonetScanMs = SystemClock.uptimeMillis();
                    scanAndApplyMonet(a, cont, holder, curCfg);
                };
            }
            h.monetRescanPending = true;
            container.postDelayed(h.monetRescan, MONET_RESCAN_DELAY_MS);
        }
    }

    private void scanAndApplyMonet(Object anim, View container, Holder h, Config c) {
        if (container == null || !c.monet) return;
        try {
            View subView = null;
            View smallLight = null;
            View bigLight = null;
            if (fCapSub != null) {
                Object o = fCapSub.get(anim);
                if (o instanceof View) subView = (View) o;
            }
            if (subView == null) subView = h.subGlassRef.get();
            if (fSmallLight != null) {
                Object o = fSmallLight.get(anim);
                if (o instanceof View) smallLight = (View) o;
            }
            if (fBigLight != null) {
                Object o = fBigLight.get(anim);
                if (o instanceof View) bigLight = (View) o;
            }

            scanCand.reset();
            scanMonetTree(container, subView, smallLight, bigLight, false, 0);

            if (scanCand.priority == 0) {
                if (h.lastMonetHadSource || h.toMonetWeight > 0f || h.curMonetWeight > 0f) {
                    h.clearMonetSourceCache();
                    setMonetTarget(anim, container, h, c, 0, 0);
                }
                return;
            }

            // 位图源优先（DualIconView 或 BitmapDrawable）
            Bitmap bmp = scanCand.bitmap;
            boolean useSrcRect = scanCand.useSrcRect;
            Drawable dr = scanCand.drawable;
            if (bmp == null && dr instanceof BitmapDrawable) {
                Bitmap bdBmp = ((BitmapDrawable) dr).getBitmap();
                if (bdBmp != null && !bdBmp.isRecycled() && bdBmp.getWidth() > 0 && bdBmp.getHeight() > 0) {
                    bmp = bdBmp;
                    useSrcRect = false;
                }
            }

            if (bmp != null) {
                int genId = bmp.getGenerationId();
                if (h.lastMonetHadSource
                        && h.lastMonetBmpRef.get() == bmp
                        && h.lastMonetBmpGen == genId
                        && h.lastMonetUseSrcRect == useSrcRect
                        && (!useSrcRect || h.lastMonetSrcRect.equals(scanCand.srcRect))) {
                    return;
                }
                h.lastMonetBmpRef = new WeakReference<>(bmp);
                h.lastMonetBmpGen = genId;
                h.lastMonetUseSrcRect = useSrcRect;
                if (useSrcRect) h.lastMonetSrcRect.set(scanCand.srcRect);
                else h.lastMonetSrcRect.setEmpty();
                h.lastMonetDrawableRef = new WeakReference<>(null);
                h.lastMonetDrawableLevel = -1;
                h.lastMonetHadSource = true;

                extractMonetFromBitmap(bmp, useSrcRect ? scanCand.srcRect : null, extractOutRgb);
                setMonetTarget(anim, container, h, c, extractOutRgb[0], extractOutRgb[1]);
                return;
            }

            if (dr != null) {
                int level = dr.getLevel();
                if (h.lastMonetHadSource
                        && h.lastMonetDrawableRef.get() == dr
                        && h.lastMonetDrawableLevel == level) {
                    return;
                }
                h.lastMonetDrawableRef = new WeakReference<>(dr);
                h.lastMonetDrawableLevel = level;
                h.lastMonetBmpRef = new WeakReference<>(null);
                h.lastMonetBmpGen = -1;
                h.lastMonetUseSrcRect = false;
                h.lastMonetSrcRect.setEmpty();
                h.lastMonetHadSource = true;

                extractMonetFromDrawable(dr, extractOutRgb);
                setMonetTarget(anim, container, h, c, extractOutRgb[0], extractOutRgb[1]);
            }
        } catch (Throwable t) {
            if (c.debug) diag("scanAndApplyMonet failed: " + t);
        } finally {
            scanCand.reset();
        }
    }

    private void scanMonetTree(View v, View subView, View smallLight, View bigLight,
                               boolean inLeftOrSwitcher, int depth) {
        if (depth > 16 || v == null) return;
        if (v == subView || v == smallLight || v == bigLight) return;
        if (v.getVisibility() != View.VISIBLE || v.getAlpha() < 0.05f) return;
        if (isPagView(v)) return;

        String name = idName(v);
        if (isMonetExcludedId(name)) return;

        // P2: DualIconView（多条合并通知左翼）
        if (scanCand.priority <= 2) {
            Bitmap dualBmp = IslandNoticeRenderer.peekDualIconBitmap(v, scanTmpRect);
            if (dualBmp != null) {
                int area = scanTmpRect.width() * scanTmpRect.height();
                if (scanCand.priority < 2 || area > scanCand.area) {
                    scanCand.priority = 2;
                    scanCand.area = area;
                    scanCand.bitmap = dualBmp;
                    scanCand.drawable = null;
                    scanCand.useSrcRect = true;
                    scanCand.srcRect.set(scanTmpRect);
                }
                return;
            }
        }

        if (v instanceof ImageView) {
            Drawable d = ((ImageView) v).getDrawable();
            if (d != null && !(d instanceof ColorDrawable)) {
                int vw = v.getWidth();
                int vh = v.getHeight();
                boolean hasSize = (vw >= 8 && vh >= 8)
                        || (d.getIntrinsicWidth() > 0 && d.getIntrinsicHeight() > 0);
                if (hasSize) {
                    int area = vw > 0 && vh > 0 ? (vw * vh) : (d.getIntrinsicWidth() * d.getIntrinsicHeight());
                    // P3（最高）：专辑封面 #album_view 或通知大卡主图标
                    if (IslandNoticeRenderer.isPrimaryNoticeIcon(v) || isAlbumOrCoverId(name)) {
                        if (scanCand.priority < 3 || area > scanCand.area) {
                            scanCand.priority = 3;
                            scanCand.area = area;
                            scanCand.bitmap = null;
                            scanCand.drawable = d;
                            scanCand.useSrcRect = false;
                            scanCand.srcRect.setEmpty();
                        }
                    } else if (inLeftOrSwitcher) {
                        // P2：左翼模板 / ImageSwitcher 当前可见图标
                        if (scanCand.priority < 2 || (scanCand.priority == 2 && area > scanCand.area)) {
                            scanCand.priority = 2;
                            scanCand.area = area;
                            scanCand.bitmap = null;
                            scanCand.drawable = d;
                            scanCand.useSrcRect = false;
                            scanCand.srcRect.setEmpty();
                        }
                    } else if (scanCand.priority <= 1 && vw >= 16 && vh >= 16) {
                        // P1（兜底）：主容器内非排除、合理长宽比的最大图像
                        float aspect = (float) vw / (float) vh;
                        if (aspect >= 0.5f && aspect <= 2.0f && area > scanCand.area) {
                            scanCand.priority = 1;
                            scanCand.area = area;
                            scanCand.bitmap = null;
                            scanCand.drawable = d;
                            scanCand.useSrcRect = false;
                            scanCand.srcRect.setEmpty();
                        }
                    }
                }
            }
            return;
        }

        if (v instanceof ViewGroup) {
            boolean nextInLeft = inLeftOrSwitcher
                    || (v instanceof ImageSwitcher)
                    || v.getClass().getName().endsWith("AtomMainIslandLeftTemplate");
            ViewGroup g = (ViewGroup) v;
            for (int i = 0, n = g.getChildCount(); i < n; i++) {
                scanMonetTree(g.getChildAt(i), subView, smallLight, bigLight, nextInLeft, depth + 1);
            }
        }
    }

    private static boolean isMonetExcludedId(String name) {
        if (name == null || name.isEmpty()) return false;
        return "menu_media".equals(name)
                || "iv_menu_item".equals(name)
                || "background_show".equals(name)
                || "small_effect_light".equals(name)
                || "big_effect_light".equals(name);
    }

    private static boolean isAlbumOrCoverId(String name) {
        if (name == null || name.isEmpty()) return false;
        if ("album_view".equals(name)) return true;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("album") || lower.contains("cover");
    }

    private void ensureMonetBuffers() {
        if (sampleBmp != null) return;
        sampleBmp = Bitmap.createBitmap(SAMPLE_SIZE, SAMPLE_SIZE, Bitmap.Config.ARGB_8888);
        sampleCanvas = new Canvas(sampleBmp);
        samplePixels = new int[SAMPLE_SIZE * SAMPLE_SIZE];
        hsvScratch = new float[3];
        hueBuckets = new float[24];
        hueSumCos = new float[24];
        hueSumSin = new float[24];
        hueSumS = new float[24];
        hueSumV = new float[24];
        sampleSavedBounds = new Rect();
        sampleSrcRect = new Rect();
        sampleDstRect = new Rect(0, 0, SAMPLE_SIZE, SAMPLE_SIZE);
        sampleBmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    }

    private void extractMonetFromBitmap(Bitmap src, Rect srcRect, int[] outRgb) {
        outRgb[0] = 0;
        outRgb[1] = 0;
        if (src == null || src.isRecycled() || src.getWidth() <= 0 || src.getHeight() <= 0) return;

        int genId = src.getGenerationId();
        boolean useRect = srcRect != null && !srcRect.isEmpty();
        int sl = useRect ? srcRect.left : 0;
        int st = useRect ? srcRect.top : 0;
        int sr = useRect ? srcRect.right : src.getWidth();
        int sb = useRect ? srcRect.bottom : src.getHeight();

        MonetCacheEntry cached = monetColorCache.get(src);
        if (cached != null && cached.genOrLevel == genId && cached.useSrcRect == useRect
                && cached.srcL == sl && cached.srcT == st && cached.srcR == sr && cached.srcB == sb) {
            outRgb[0] = cached.maskRgb;
            outRgb[1] = cached.brightRgb;
            return;
        }

        ensureMonetBuffers();
        sampleBmp.eraseColor(0);
        if (useRect) sampleSrcRect.set(sl, st, sr, sb);

        Bitmap swCopy = null;
        try {
            Bitmap drawSrc = src;
            if (src.getConfig() == Bitmap.Config.HARDWARE) {
                swCopy = src.copy(Bitmap.Config.ARGB_8888, false);
                if (swCopy == null) return;
                drawSrc = swCopy;
            }
            sampleCanvas.drawBitmap(drawSrc, useRect ? sampleSrcRect : null, sampleDstRect, sampleBmpPaint);
            extractMonetFromSampleBuffer(outRgb);
            monetColorCache.put(src, new MonetCacheEntry(
                    genId, useRect, sl, st, sr, sb, outRgb[0], outRgb[1]));
        } catch (Throwable ignored) {
            outRgb[0] = 0;
            outRgb[1] = 0;
        } finally {
            if (swCopy != null) {
                swCopy.recycle();
            }
        }
    }

    private void extractMonetFromDrawable(Drawable d, int[] outRgb) {
        outRgb[0] = 0;
        outRgb[1] = 0;
        if (d == null) return;

        int level = d.getLevel();
        MonetCacheEntry cached = monetColorCache.get(d);
        if (cached != null && cached.genOrLevel == level && !cached.useSrcRect) {
            outRgb[0] = cached.maskRgb;
            outRgb[1] = cached.brightRgb;
            return;
        }

        ensureMonetBuffers();
        sampleBmp.eraseColor(0);
        sampleSavedBounds.set(d.getBounds());
        try {
            d.setBounds(0, 0, SAMPLE_SIZE, SAMPLE_SIZE);
            d.draw(sampleCanvas);
            extractMonetFromSampleBuffer(outRgb);
            monetColorCache.put(d, new MonetCacheEntry(level, false, 0, 0, 0, 0, outRgb[0], outRgb[1]));
        } catch (Throwable ignored) {
            outRgb[0] = 0;
            outRgb[1] = 0;
        } finally {
            try {
                d.setBounds(sampleSavedBounds);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 24 桶环形色相直方图聚类 + 黄绿防脏提亮 + 纯白/灰图标回落中性 0。 */
    private void extractMonetFromSampleBuffer(int[] outRgb) {
        outRgb[0] = 0;
        outRgb[1] = 0;
        sampleBmp.getPixels(samplePixels, 0, SAMPLE_SIZE, 0, 0, SAMPLE_SIZE, SAMPLE_SIZE);
        Arrays.fill(hueBuckets, 0f);
        Arrays.fill(hueSumCos, 0f);
        Arrays.fill(hueSumSin, 0f);
        Arrays.fill(hueSumS, 0f);
        Arrays.fill(hueSumV, 0f);

        int opaqueCount = 0;
        int colorfulCount = 0;
        for (int i = 0; i < samplePixels.length; i++) {
            int px = samplePixels[i];
            int a = (px >>> 24) & 0xFF;
            if (a < 128) continue;
            opaqueCount++;
            Color.colorToHSV(px, hsvScratch);
            float h = hsvScratch[0];
            float s = hsvScratch[1];
            float v = hsvScratch[2];
            if (v < 0.14f || s < 0.18f || (s < 0.16f && v > 0.85f)) continue;
            colorfulCount++;
            int b = ((int) (h / 15f)) % 24;
            if (b < 0) b += 24;
            float w = (0.35f + 0.65f * s) * (0.4f + 0.6f * (1f - Math.abs(v - 0.58f)));
            double rad = Math.toRadians(h);
            hueBuckets[b] += w;
            hueSumCos[b] += (float) (Math.cos(rad) * w);
            hueSumSin[b] += (float) (Math.sin(rad) * w);
            hueSumS[b] += s * w;
            hueSumV[b] += v * w;
        }

        if (opaqueCount < 8 || colorfulCount < Math.max(6, Math.round(opaqueCount * 0.06f))) {
            return;
        }

        int bestCenter = -1;
        float bestWinW = 0f;
        for (int b = 0; b < 24; b++) {
            int prev = (b + 23) % 24;
            int next = (b + 1) % 24;
            float winW = hueBuckets[prev] + hueBuckets[b] + hueBuckets[next];
            if (winW > bestWinW) {
                bestWinW = winW;
                bestCenter = b;
            }
        }
        if (bestCenter < 0 || bestWinW <= 0.001f) return;

        int b0 = (bestCenter + 23) % 24;
        int b1 = bestCenter;
        int b2 = (bestCenter + 1) % 24;
        float sumCos = hueSumCos[b0] + hueSumCos[b1] + hueSumCos[b2];
        float sumSin = hueSumSin[b0] + hueSumSin[b1] + hueSumSin[b2];
        float domH = (float) Math.toDegrees(Math.atan2(sumSin, sumCos));
        if (domH < 0f) domH += 360f;
        float domS = (hueSumS[b0] + hueSumS[b1] + hueSumS[b2]) / bestWinW;
        float domV = (hueSumV[b0] + hueSumV[b1] + hueSumV[b2]) / bestWinW;

        // 通道 1：Mask_2 氛围光晕色（黄绿 40..80° 提亮限饱和防发脏）
        float sMask = clamp(domS, 0.32f, 0.54f);
        float vMask = clamp(domV, 0.45f, 0.68f);
        if (domH >= 40f && domH <= 80f) {
            vMask = clamp(domV, 0.58f, 0.72f);
            sMask = Math.min(sMask, 0.48f);
        }
        hsvScratch[0] = domH;
        hsvScratch[1] = sMask;
        hsvScratch[2] = vMask;
        int maskRgb = Color.HSVToColor(hsvScratch) & 0x00FFFFFF;
        if (maskRgb == 0) maskRgb = 0x010101;

        // 通道 2：InnerStrokeLight 与底部弧光高亮色
        hsvScratch[0] = domH;
        hsvScratch[1] = clamp(domS, 0.38f, 0.60f);
        hsvScratch[2] = 1.0f;
        int brightRgb = Color.HSVToColor(hsvScratch) & 0x00FFFFFF;
        if (brightRgb == 0) brightRgb = 0xFFFFFF;

        outRgb[0] = maskRgb;
        outRgb[1] = brightRgb;
    }

    private void setMonetTarget(Object anim, View container, Holder h, Config c,
                                int targetMaskRgb, int targetBrightRgb) {
        boolean targetHasColor = (targetMaskRgb != 0);
        float targetWeight = targetHasColor ? 1f : 0f;
        if (targetHasColor) {
            if (h.toMonetWeight >= 0.99f
                    && h.toMonetMaskRgb == targetMaskRgb
                    && h.toMonetBrightRgb == targetBrightRgb) {
                return;
            }
        } else {
            if (h.toMonetWeight <= 0.004f && h.curMonetWeight <= 0.004f) {
                return;
            }
            if (h.monetAnimating && h.toMonetWeight <= 0.004f) {
                return;
            }
        }

        boolean curHasColor = h.curMonetWeight > 0.004f && h.curMonetMaskRgb != 0;
        if (!curHasColor && targetHasColor) {
            // 中性 -> 有色：锁定目标色相，weight 0 -> 1 渐入
            h.fromMonetMaskRgb = targetMaskRgb;
            h.toMonetMaskRgb = targetMaskRgb;
            h.fromMonetBrightRgb = targetBrightRgb;
            h.toMonetBrightRgb = targetBrightRgb;
            h.fromMonetWeight = 0f;
            h.toMonetWeight = 1f;
        } else if (curHasColor && !targetHasColor) {
            // 有色 -> 中性：保持原色相，weight cur -> 0 渐出
            h.fromMonetMaskRgb = h.curMonetMaskRgb;
            h.toMonetMaskRgb = h.curMonetMaskRgb;
            h.fromMonetBrightRgb = h.curMonetBrightRgb;
            h.toMonetBrightRgb = h.curMonetBrightRgb;
            h.fromMonetWeight = h.curMonetWeight;
            h.toMonetWeight = 0f;
        } else {
            // 有色 A -> 有色 B：sRGB 平滑过渡
            h.fromMonetMaskRgb = h.curMonetMaskRgb;
            h.toMonetMaskRgb = targetMaskRgb;
            h.fromMonetBrightRgb = h.curMonetBrightRgb;
            h.toMonetBrightRgb = targetBrightRgb;
            h.fromMonetWeight = h.curMonetWeight;
            h.toMonetWeight = targetWeight;
        }

        h.monetAnimStartMs = SystemClock.uptimeMillis();
        h.monetAnimating = true;
        if (c.debug) {
            diag("monet target -> #" + Integer.toHexString(targetMaskRgb)
                    + " bright=#" + Integer.toHexString(targetBrightRgb));
        }

        if (h.monetTick == null) {
            final Holder holder = h;
            h.monetTick = () -> stepMonetAnimation(holder);
        }
        if (container != null) {
            container.removeCallbacks(h.monetTick);
            container.postOnAnimation(h.monetTick);
        }
    }

    private void stepMonetAnimation(Holder h) {
        if (!h.monetAnimating) return;
        Config c = cfg;
        Object anim = h.animRef.get();
        View container = h.containerRef.get();
        if (!c.on || !c.monet || h.dot || !h.materialActive
                || anim == null || container == null
                || !container.isAttachedToWindow() || !readBlurVisible(anim)) {
            h.monetAnimating = false;
            return;
        }

        long elapsed = SystemClock.uptimeMillis() - h.monetAnimStartMs;
        float raw = clamp(elapsed / (float) MONET_ANIM_MS, 0f, 1f);
        float inv = 1f - raw;
        float ease = 1f - inv * inv * inv;

        h.curMonetMaskRgb = mixRgb(h.fromMonetMaskRgb, h.toMonetMaskRgb, ease);
        h.curMonetBrightRgb = mixRgb(h.fromMonetBrightRgb, h.toMonetBrightRgb, ease);
        h.curMonetWeight = h.fromMonetWeight + (h.toMonetWeight - h.fromMonetWeight) * ease;

        if (raw >= 1f) {
            h.monetAnimating = false;
            if (h.toMonetWeight <= 0.004f) {
                h.curMonetMaskRgb = 0;
                h.curMonetBrightRgb = 0;
                h.curMonetWeight = 0f;
                h.toMonetMaskRgb = 0;
                h.toMonetBrightRgb = 0;
            }
        }

        h.lastMonetTickMs = SystemClock.uptimeMillis();
        syncDynamicMaterial(anim, container, h, c, false);
        if (c.adaptive && readExpandFraction(anim, h) > 0.05f) {
            container.invalidate();
        }

        if (h.monetAnimating) {
            container.postOnAnimation(h.monetTick);
        }
    }

    private void cancelMonet(Holder h, View container) {
        if (h == null) return;
        if (container != null) {
            if (h.monetTick != null) container.removeCallbacks(h.monetTick);
            if (h.monetRescan != null) container.removeCallbacks(h.monetRescan);
        }
        h.monetAnimating = false;
        h.monetRescanPending = false;
        h.curMonetMaskRgb = 0;
        h.curMonetBrightRgb = 0;
        h.curMonetWeight = 0f;
        h.fromMonetMaskRgb = 0;
        h.toMonetMaskRgb = 0;
        h.fromMonetBrightRgb = 0;
        h.toMonetBrightRgb = 0;
        h.fromMonetWeight = 0f;
        h.toMonetWeight = 0f;
        h.clearMonetSourceCache();
    }

    private static int clampAlpha(float a) {
        return Math.max(0, Math.min(255, Math.round(a * 255f)));
    }

    private static int mixRgb(int rgbA, int rgbB, float t) {
        float k = clamp(t, 0f, 1f);
        int ar = (rgbA >>> 16) & 0xFF;
        int ag = (rgbA >>> 8) & 0xFF;
        int ab = rgbA & 0xFF;
        int br = (rgbB >>> 16) & 0xFF;
        int bg = (rgbB >>> 8) & 0xFF;
        int bb = rgbB & 0xFF;
        int r = Math.round(ar + (br - ar) * k);
        int g = Math.round(ag + (bg - ag) * k);
        int b = Math.round(ab + (bb - ab) * k);
        return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    private static boolean rgbClose(int rgb1, int rgb2, int tol) {
        if (rgb1 < 0 || rgb2 < 0) return false;
        int dr = Math.abs(((rgb1 >>> 16) & 0xFF) - ((rgb2 >>> 16) & 0xFF));
        int dg = Math.abs(((rgb1 >>> 8) & 0xFF) - ((rgb2 >>> 8) & 0xFF));
        int db = Math.abs((rgb1 & 0xFF) - (rgb2 & 0xFF));
        return dr < tol && dg < tol && db < tol;
    }

    // ==================== 音乐卡片去黑底（可无损还原） ====================

    private void fixOpaqueBackgrounds(Object anim, Holder h, boolean glassActive, Config c) {
        try {
            if (!glassActive) {
                restoreOpaqueBackgrounds(h);
                return;
            }
            View container = getContainer(anim, h);
            if (container == null) return;
            long now = SystemClock.uptimeMillis();
            if (now - h.lastBgScanMs < 250) return;
            h.lastBgScanMs = now;
            scanOpaqueBg(container, h, 0, c);
        } catch (Throwable t) {
            Log.w(TAG, "fixOpaqueBackgrounds failed", t);
        }
    }

    private void scanOpaqueBg(View v, Holder h, int depth, Config c) {
        if (depth > 14 || v == null) return;
        if (v.getId() != View.NO_ID) {
            Drawable bg = v.getBackground();
            if (bg instanceof ColorDrawable
                    && Color.alpha(((ColorDrawable) bg).getColor()) > 0
                    && "background_show".equals(idName(v))) {
                h.hiddenBgs.put(v, bg);
                v.setBackground(null);
                if (c.debug) diag("cleared opaque background_show (#" + Integer.toHexString(((ColorDrawable) bg).getColor()) + ")");
            }
        }
        if (v instanceof ViewGroup && v.getVisibility() != View.GONE) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0, n = g.getChildCount(); i < n; i++) {
                scanOpaqueBg(g.getChildAt(i), h, depth + 1, c);
            }
        }
    }

    private void restoreOpaqueBackgrounds(Holder h) {
        if (h.hiddenBgs.isEmpty()) return;
        for (Map.Entry<View, Drawable> e : new ArrayList<>(h.hiddenBgs.entrySet())) {
            View v = e.getKey();
            Drawable orig = e.getValue();
            if (v != null && orig != null && v.getBackground() == null) {
                v.setBackground(orig);
            }
        }
        h.hiddenBgs.clear();
    }

    // ==================== 两层光效（备份与无损还原） ====================

    private void fixEffectLights(Object anim, Holder h, boolean glassActive, Config c) {
        try {
            if (!glassActive) {
                restoreEffectLights(h);
                return;
            }
            suppressLightField(anim, h, fSmallLight, c);
            suppressLightField(anim, h, fBigLight, c);
        } catch (Throwable t) {
            Log.w(TAG, "fixEffectLights failed", t);
        }
    }

    private void suppressLightField(Object anim, Holder h, Field f, Config c) throws IllegalAccessException {
        if (f == null) return;
        Object o = f.get(anim);
        if (!(o instanceof View)) return;
        View v = (View) o;
        float curAlpha = v.getAlpha();
        Float saved = h.hiddenLights.get(v);
        if (saved == null) {
            h.hiddenLights.put(v, curAlpha);
            if (c.debug) diag("hide effect light " + idName(v) + " alpha=" + curAlpha);
        } else if (curAlpha > 0f) {
            // 原生在隐藏期间更新了目标 alpha，同步最新备份值防止还原时偏暗
            h.hiddenLights.put(v, curAlpha);
        }
        if (curAlpha != 0f) v.setAlpha(0f);
    }

    private void restoreEffectLights(Holder h) {
        if (h.hiddenLights.isEmpty()) return;
        for (Map.Entry<View, Float> e : new ArrayList<>(h.hiddenLights.entrySet())) {
            View v = e.getKey();
            Float origAlpha = e.getValue();
            if (v != null && origAlpha != null) {
                v.setAlpha(origAlpha);
            }
        }
        h.hiddenLights.clear();
    }

    // ==================== 充电 PAG 去黑底（仅容器子树 + 备份还原） ====================

    private static boolean isPagView(View v) {
        return v instanceof TextureView && v.getClass().getName().endsWith("PAGView");
    }

    private RenderEffect unblack() {
        if (unblackFx == null) {
            unblackFx = RenderEffect.createRuntimeShaderEffect(new RuntimeShader(UNBLACK_AGSL), "content");
        }
        return unblackFx;
    }

    private RenderEffect composedFx(View v) {
        RenderEffect orig = theirFx.get(v);
        return orig == null ? unblack() : RenderEffect.createChainEffect(unblack(), orig);
    }

    private void fixLumaKey(Object anim, Holder h, boolean glassActive, Config c) {
        try {
            if (!glassActive) {
                restoreLumaKey(h);
                return;
            }
            View container = getContainer(anim, h);
            long now = SystemClock.uptimeMillis();
            if (container != null && now - h.lastPagScanMs > 250) {
                h.lastPagScanMs = now;
                findPag(container, h, 0);
            }
            if (!h.pagViews.isEmpty()) {
                for (View v : new ArrayList<>(h.pagViews.keySet())) {
                    if (v != null && v.isAttachedToWindow()) {
                        setPagKey(h, v, true, c);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "fixLumaKey failed", t);
        }
    }

    private void findPag(View v, Holder h, int depth) {
        if (depth > 14 || v == null) return;
        if (isPagView(v)) {
            h.pagViews.put(v, Boolean.TRUE);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0, n = g.getChildCount(); i < n; i++) {
                findPag(g.getChildAt(i), h, depth + 1);
            }
        }
    }

    private void setPagKey(Holder h, View v, boolean on, Config c) {
        boolean has = h.keyedPags.containsKey(v);
        if (on == has) return;
        boolean prevSelf = SELF_FX.get();
        SELF_FX.set(true);
        try {
            if (on) {
                h.keyedPags.put(v, Boolean.TRUE);
                globalKeyedPags.put(v, Boolean.TRUE);
                v.setRenderEffect(composedFx(v));
            } else {
                h.keyedPags.remove(v);
                globalKeyedPags.remove(v);
                v.setRenderEffect(theirFx.get(v));
            }
        } catch (Throwable t) {
            h.keyedPags.remove(v);
            globalKeyedPags.remove(v);
            Log.w(TAG, "unblack failed on " + idName(v), t);
        } finally {
            SELF_FX.set(prevSelf);
        }
        v.invalidate();
        if (c != null && c.debug) diag((on ? "unblack on " : "unblack off ") + v.getClass().getSimpleName());
    }

    private void restoreLumaKey(Holder h) {
        if (h.keyedPags.isEmpty()) return;
        for (View v : new ArrayList<>(h.keyedPags.keySet())) {
            if (v != null) setPagKey(h, v, false, null);
        }
        h.keyedPags.clear();
    }

    // ==================== 卡滞自愈 ====================

    private void reviveStuckBlur(Object anim, Holder h, boolean blurVisible, Config c) {
        if (blurVisible || mUpdateBlur == null) return;
        try {
            if (!shouldForce(anim)) return;
            long now = SystemClock.uptimeMillis();
            if (now - h.lastReviveMs < 300) return;
            h.lastReviveMs = now;
            View container = getContainer(anim, h);
            if (container == null) return;
            container.post(() -> {
                if (!cfg.on) return;
                try {
                    if (!readBlurVisible(anim) && shouldForce(anim)) {
                        mUpdateBlur.invoke(anim, true);
                        container.invalidate();
                        if (c.debug) diag("revived stuck blur");
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "revive blur failed", t);
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "reviveStuckBlur failed", t);
        }
    }

    // ==================== 亮背景自动反相（默认关闭，零开销） ====================

    private void updateTextInvert(Object anim, Holder h, boolean glassActive, Config c) {
        if (invertBroken) return;
        View container = getContainer(anim, h);
        if (container == null) return;
        if (!c.autoInvert || !glassActive || !container.isAttachedToWindow()) {
            restoreInvert(h, container);
            return;
        }
        try {
            Object cap = fMainCapsule.get(anim);
            RectF r = null;
            if (cap != null) {
                ensureCapsuleMethods(cap);
                r = (RectF) mGetDisplayRect.invoke(cap);
            }
            if (r == null || r.isEmpty()) {
                restoreInvert(h, container);
                return;
            }
            ensureSampler(container, r, c);
            applyInvert(container, h, lightBg, c);
        } catch (Throwable t) {
            invertBroken = true;
            stopSampler();
            restoreInvert(h, container);
            warn("text invert disabled", t);
        }
    }

    private void ensureSampler(View container, RectF r, Config c) throws Throwable {
        container.getLocationOnScreen(sampleLoc);
        wantRect.set(
                sampleLoc[0] + Math.round(r.left), sampleLoc[1] + Math.round(r.top),
                sampleLoc[0] + Math.round(r.right), sampleLoc[1] + Math.round(r.bottom));
        if (wantRect.width() <= 0 || wantRect.height() <= 0) return;
        if (sampler != null && samplerHost == container
                && Math.abs(wantRect.left - sampleRect.left) <= 8
                && Math.abs(wantRect.right - sampleRect.right) <= 8
                && Math.abs(wantRect.top - sampleRect.top) <= 8
                && Math.abs(wantRect.bottom - sampleRect.bottom) <= 8) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (samplerHost != null && now - lastSampleReg < 200) return;
        Object root = container.getRootSurfaceControl();
        if (root == null || container.getDisplay() == null) return;
        Method getSc = mGetSurfaceControl;
        if (getSc == null || !getSc.getDeclaringClass().isInstance(root)) {
            getSc = mGetSurfaceControl = root.getClass().getMethod("getSurfaceControl");
        }
        SurfaceControl sc = (SurfaceControl) getSc.invoke(root);
        if (sc == null || !sc.isValid()) return;

        if (sampler == null) {
            sampler = new CompositionSamplingListener(container.getContext().getMainExecutor()) {
                @Override
                public void onSampleCollected(float luma) {
                    onLuma(luma);
                }
            };
        } else if (samplerHost != null) {
            CompositionSamplingListener.unregister(sampler);
        }
        if (samplerHost != container) {
            if (samplerHost != null) samplerHost.removeOnAttachStateChangeListener(samplerDetach);
            container.addOnAttachStateChangeListener(samplerDetach);
        }
        CompositionSamplingListener.register(sampler, container.getDisplay().getDisplayId(), sc, new Rect(wantRect));
        sampleRect.set(wantRect);
        samplerHost = container;
        lastSampleReg = now;
        if (c.debug) diag("sampler -> " + wantRect.toShortString());
    }

    private void onLuma(float luma) {
        View host = samplerHost;
        if (host == null || !cfg.on || !cfg.autoInvert) return;
        boolean nl = lightBg ? luma > INVERT_LO : luma > INVERT_HI;
        if (cfg.debug) diag("luma=" + luma + " light=" + nl);
        if (nl == lightBg) return;
        lightBg = nl;
        host.postInvalidateOnAnimation();
    }

    private void stopSampler() {
        View prev = samplerHost;
        if (sampler != null && prev != null) {
            try {
                CompositionSamplingListener.unregister(sampler);
            } catch (Throwable ignored) {
            }
        }
        if (prev != null) prev.removeOnAttachStateChangeListener(samplerDetach);
        samplerHost = null;
        sampleRect.setEmpty();
        lightBg = false;
    }

    private void applyInvert(View container, Holder h, boolean on, Config c) {
        if (!on) {
            restoreInvertedViews(h, c);
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - h.lastTextScanMs < 250 && !h.invertedViews.isEmpty()) return;
        h.lastTextScanMs = now;
        if (invertPaint == null) {
            invertPaint = new Paint();
            invertPaint.setColorFilter(new ColorMatrixColorFilter(new float[]{
                    -1, 0, 0, 0, 255,
                    0, -1, 0, 0, 255,
                    0, 0, -1, 0, 255,
                    0, 0, 0, 1, 0}));
        }
        int before = h.invertedViews.size();
        scanTextForInvert(container, h, 0);
        if (c.debug && h.invertedViews.size() != before) diag("text invert on, views=" + h.invertedViews.size());
    }

    private void restoreInvert(Holder h, View container) {
        if (container != null && samplerHost == container) {
            stopSampler();
        }
        restoreInvertedViews(h, null);
    }

    private void restoreInvertedViews(Holder h, Config c) {
        if (h.invertedViews.isEmpty()) return;
        for (Map.Entry<View, Integer> e : new ArrayList<>(h.invertedViews.entrySet())) {
            View v = e.getKey();
            Integer lt = e.getValue();
            if (v != null && lt != null) {
                v.setLayerType(lt, null);
            }
        }
        h.invertedViews.clear();
        if (c != null && c.debug) diag("text invert off");
    }

    private void scanTextForInvert(View v, Holder h, int depth) {
        if (depth > 16 || v == null || v.getVisibility() != View.VISIBLE) return;
        String name = idName(v);
        if ("menu_media".equals(name) || "album_view".equals(name)) return;
        if (v instanceof TextView || isProgress(v)
                || (v instanceof ImageView && "iv_menu_item".equals(name))) {
            if (!h.invertedViews.containsKey(v)) {
                h.invertedViews.put(v, v.getLayerType());
                v.setLayerType(View.LAYER_TYPE_HARDWARE, invertPaint);
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0, n = g.getChildCount(); i < n; i++) {
                scanTextForInvert(g.getChildAt(i), h, depth + 1);
            }
        }
    }

    private static boolean isProgress(View v) {
        if (v instanceof ProgressBar) return true;
        CharSequence cn = v.getAccessibilityClassName();
        return cn != null && (cn.toString().endsWith("SeekBar") || cn.toString().endsWith("ProgressBar"));
    }

    // ==================== 工具与日志 ====================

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

    private static boolean isContainer(Class<?> c) {
        for (; c != null && c != View.class; c = c.getSuperclass()) {
            if (CONTAINER.equals(c.getName())) return true;
        }
        return false;
    }

    private static Method optViewMethod(String name, Class<?>... types) {
        try {
            return View.class.getMethod(name, types);
        } catch (Throwable ignored) {
            return null;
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

    private static float parseFloat(String key, float def) {
        try {
            float v = Float.parseFloat(Conf.get(key, String.valueOf(def)).trim());
            return Float.isFinite(v) ? v : def;
        } catch (Throwable t) {
            return def;
        }
    }

    private static int parseInt(String key, int def) {
        try {
            return Integer.parseInt(Conf.get(key, String.valueOf(def)).trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private synchronized void diag(String s) {
        if (!cfg.debug) return;
        if (s.equals(lastDiag)) return;
        long now = SystemClock.uptimeMillis();
        if (now - diagWindow > 1000) {
            diagWindow = now;
            diagCount = 0;
        }
        if (++diagCount > 20) return;
        lastDiag = s;
        Log.i(TAG, "[diag] " + s);
    }

    private void info(String s) {
        Log.i(TAG, s);
        try { module.log(Log.INFO, TAG, s); } catch (Throwable ignored) { }
    }

    private void warn(String s, Throwable t) {
        Log.w(TAG, s, t);
        try { module.log(Log.WARN, TAG, s, t); } catch (Throwable ignored) { }
    }
}
