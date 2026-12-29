package io.github.luze0y.fucsuperx;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.TrafficStats;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.RelativeLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

import static io.github.luze0y.fucsuperx.SbGlyph.NET_CELL;
import static io.github.luze0y.fucsuperx.SbGlyph.NET_NONE;
import static io.github.luze0y.fucsuperx.SbGlyph.NET_WIFI;

/**
 * 状态栏液态玻璃胶囊（SystemUI 主进程）。各款图标样式均可挂载到 Vivo 锁屏状态栏。
 *
 * 隐藏原生的网速、移动信号、Wi-Fi 与电池图标（可选隐藏左侧时钟），在 system_icons 末尾放一个自绘内容视图（Cap）：
 *   左侧：上排「网速  电池温度」，下排大号时间；
 *   右侧圆环：外圈为电量（缺口在下方），顶部压在圆环上的电量数字，充电时数字旁显示闪电（快充为双闪电）；
 *            环内显示当前使用的网络：Wi-Fi 时为按信号点亮的 Wi-Fi 图标，数据网络时为 4G / 5G / 5GA 等；
 *            底部断开处为移动信号点，每张卡一排（双卡两排）。
 * 数字和闪电压在圆环上时只在字形周围抠出一圈空隙，圆弧长度不随充电状态或数字位数变化。
 * 玻璃背景（Bg）是 system_icons 同级、垫在最底层的另一个视图，每帧按实际位置覆盖「图标容器里仍可见的其他图标
 * （蓝牙、闹钟、定位、副 Wi-Fi 等）+ 自绘内容」，图标出现 / 消失 / 位移动画时胶囊随之伸缩。
 * 布局参考 HyperDuo（GPL-3.0，github.com/yixing233/HyperDuo）的胶囊样式，按 OriginOS 结构重写。
 *
 * 胶囊高度可以超过 system_icons：两个视图都按设定高度布局、关闭 system_icons 的子视图裁剪，
 * 只受状态栏本身高度限制（以 system_icons 的竖直中心计算可容纳的最大高度）。
 *
 * 数据全部来自公开接口：时间（TIME_TICK）、电池（BATTERY_CHANGED，含温度；vivo 扩展字段 engine 为 1 / 3 时为快充）、
 * 网速（TrafficStats 每秒采样，熄屏不采样）、默认网络（ConnectivityManager 默认网络回调）、Wi-Fi 信号（RSSI_CHANGED）、
 * 各卡信号与网络制式（TelephonyCallback：信号强度 / 服务状态 / 显示信息）。
 * 深浅色取电池视图收到的 onDarkChanged，按胶囊自身位置计算图标颜色。
 *
 * 原生图标的隐藏：网速 / 移动信号 / Wi-Fi 加入 StatusIconContainer 的忽略槽位（每次测量前补回，系统清空也不丢）；
 * 电池设为 GONE（每帧检查，被系统改回立即再隐藏）；时钟拦截 Clock.setVisibility。关闭后全部还原。
 *
 * 玻璃材质完全独立：先 setMaterial 打开系统玻璃管线（折射 / 边缘高光需要 style ≥ 0），再用本模块参数重写观感，
 * 不受「系统液态玻璃」页倍数影响（SystemGlass 通过 owns() 跳过）。材质不可用时画一层圆角底兜底。
 *
 * 键（远程偏好 / persist.land.*）：
 *   sb_capsule 总开关         sb_capsule_bg 玻璃背景
 *   sb_capsule_clock_hide 隐藏左侧时钟（开：时间显示在胶囊里；关：左侧保留系统时钟，胶囊不显示时间）
 *     sb_capsule_speed 显示网速   sb_capsule_temp 显示电池温度
 *   sb_capsule_color 电量着色（充电绿 / 省电黄 / 低电红）           sb_capsule_text 文字大小倍数
 *   sb_capsule_h 玻璃长胶囊大小（高度）dp，中心对齐原子岛（不影响内容）   sb_capsule_ring 圆环高度 dp（最大 35）
 *   sb_capsule_style 图标样式：1 圆环（底部信号点）/ 2 三层环 / 3 双侧点 / 4 自定义 / 5 iOS
 *   sb_capsule_ring_w 电量环粗细倍数   sb_capsule_dot_w 信号点（三层环为信号环）粗细倍数（0.5~1.6）
 *   sb_capsule_tone auto / dark / light   sb_capsule_tint 底色浓度   sb_capsule_blur 模糊半径   sb_capsule_sat 饱和度
 *   sb_capsule_alpha 整体不透明度   sb_capsule_refr / _refr_r 折射强度 / 范围   sb_capsule_light / _light_w 边缘高光强度 / 宽度
 *   sb_capsule_center / _offset 锚定中轴与垂直微调   sb_capsule_gap 自绘内容与左侧原生图标间距
 */
final class SbCapsule {
    static final String PROP_SPEED_STYLE = "persist.land.sb_capsule_speed_style";
    static final String PROP_GAP = "persist.land.sb_capsule_gap";
    static final String SPEED_CUSTOM = "custom";
    static final String SPEED_NATIVE = "native";
    static final float GAP_DEFAULT = -4f;
    static final float GAP_MIN = -12f;
    static final float GAP_MAX = 12f;

    private static final String TAG = "FucSuperX";
    private static final String SYSUI = "com.android.systemui";
    private static final String PSBV = "com.android.systemui.statusbar.phone.PhoneStatusBarView";
    private static final String KEYGUARD_BAR = "com.vivo.systemui.statusbar.phone.VivoKeyguardStatusBarView";
    private static final String SIC = "com.android.systemui.statusbar.phone.StatusIconContainer";
    private static final String NOTI_ICONS = "com.vivo.systemui.statusbar.phone.VivoNotificationIconContainer";
    private static final String BATTERY = "com.vivo.systemui.battery.VivoBatteryMeterView";
    private static final String CLOCK = "com.android.systemui.statusbar.policy.Clock";
    private static final String DARK = "com.android.systemui.plugins.DarkIconDispatcher";
    private static final String SLOT_NETWORK_SPEED = "network_speed";
    private static final String SLOT_VPN = "vpn";
    /** 由胶囊接管、从图标容器隐藏的槽位（原生网速模式下动态放行 network_speed）。 */
    private static final String[] HIDE_NETWORK = {"mobile", "wifi", "airplane", SbSignalStack.STACKED,
            SbSignalStack.SIMPLE_TYPE, SbSignalStack.VIRTUAL_ONE, SbSignalStack.VIRTUAL_OTHER};
    private static final int CT = 2;
    private static final int TONE_DARK = 0x1C1C20, TONE_LIGHT = 0xF4F4F7;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final boolean DEBUG = false;

    private final XposedModule module;
    private volatile boolean on = true, glassOn = false, hideClock = false, showSpeed = true, showTemp = true, colorful = false;
    private volatile String speedStyle = SPEED_CUSTOM;
    private boolean mergeVpn; // main thread
    private volatile SbGlyph.Drain drain = SbGlyph.Drain.AUTO;
    private volatile String tone = "auto";
    private int style = 1;
    private IosLayout ios = IosLayout.DEFAULT;
    private final IosClock iosClock = new IosClock();
    private boolean iosFailed;
    private SbGlyph.Layout layout;
    private SbWifiGeometry.Style wifiStyle = SbWifiGeometry.Style.ROUNDED;
    private boolean showOnKeyguard, showDualWifi;
    /** 锚定中轴：优先跟随可见原生图标的绘制区域。 */
    private boolean centerAnchor;
    /** 相对校准后中轴的垂直微调，单位 dp，正数下移。 */
    private float centerOffset;
    /** 自绘内容与左侧原生图标之间的间距，负数收紧，正数拉开。 */
    private volatile float iconGapDp = GAP_DEFAULT;
    /** 电池隐藏前的相对行中心偏移；不缓存会随窗口移动而失效的屏幕坐标。 */
    private float nativeBatteryOffsetDp = Float.NaN, nativeBatteryRowHeightDp = Float.NaN;
    private final Rect nativeBounds = new Rect();
    private final RectF nativeImageBounds = new RectF();
    private final float[] nativeIconCenters = new float[32];
    private KeyguardBar keyguardBar;
    /** 内容（文字与圆环）区域高度 dp：固定，文字字号按它计算，与玻璃高度无关。 */
    private static final float CONTENT_DP = 40f;
    private volatile float hDp = 32, ringDp = 32, textK = 1f, ringWK = 1f, dotK = 1f;
    private volatile float tint = 0f, blur = 0f, sat = 20f, alpha = 1f, refr = 300f, refrR = 24f,
            light = 0.5f, lightW = 2f;

    // 状态栏图标颜色（onDarkChanged）：内容用 fg，dark > 0.5 为深色图标（背景偏亮）
    private int fg = Color.WHITE;
    private float dark;

    /** 原子岛挤压档位：0 全显；末档为圆环，或 iOS 样式的信号和电池。 */
    private static final int TIER_FULL = 0;
    private static final int MAX_TIERS = 9;
    /** 原子岛与右侧状态栏内容之间的最小安全间距（dp）。 */
    private static final float ISLAND_GAP_DP = 4f;
    /** 空间恢复时的宽度回滞（dp）与时间防抖（ms），避免原子岛动画回弹导致闪烁，同时确保窄胶囊回退可恢复网速+温度。 */
    private static final float RECOVER_HYST_DP = 2.5f;
    private static final long RECOVER_DELAY_MS = 180L;
    private static final int ICON_STATE_HIDDEN = 2;

    private Field fIgnored, fIsland, fAvoidTx, fSafetyMargin, fLayoutStates;
    private Field fStateVis, fStateX, fStateAlpha, fStateIslandAnim;
    private Method mIconVisible, mSlot, mGetViewState;
    private int iconStateTag;
    private Method mGetTint, mInAreas;
    private WeakReference<View> wPsbv = new WeakReference<>(null), wBattery = new WeakReference<>(null),
            wClock = new WeakReference<>(null), wEndSide = new WeakReference<>(null),
            wNotiIcons = new WeakReference<>(null);
    private WeakReference<ViewGroup> wSys = new WeakReference<>(null), wIcons = new WeakReference<>(null);
    private WeakReference<Cap> wCap = new WeakReference<>(null);
    private WeakReference<Bg> wBg = new WeakReference<>(null);
    private final Set<String> added = new HashSet<>(); // 本模块加进忽略槽位的
    private boolean selfSet;
    private int batteryVisibility = -1;
    private volatile int clockWant = View.VISIBLE; // 系统最近一次要求的时钟可见性
    private final int[] locA = new int[2], locB = new int[2];

    // 原子岛挤压状态（主线程访问）
    private int squeezeTier = TIER_FULL;
    private boolean nativeSpeedYielded;
    private float lastNativeSpeedW;
    private int pendingRecoverRank = -1;
    private boolean islandActive;
    private float islandEdgeScreen = Float.NaN;
    private float lastIslandEdge = Float.NaN;
    private final Runnable recoverTick = () -> {
        int target = pendingRecoverRank;
        pendingRecoverRank = -1;
        if (!on || target < 0 || target >= currentSqueezeRank()) return;
        syncSqueeze(true);
    };

    private static Method mSetMaterial, mClear, mRegion, mAlpha, mFps, mLight, mGlass, mCustom13;

    SbCapsule(XposedModule module) {
        this.module = module;
    }

    /** 该 View 是否是本模块的胶囊（SystemGlass 据此跳过，不套用系统液态玻璃倍数）。 */
    static boolean owns(Object v) {
        return v instanceof Bg || v instanceof Cap;
    }

    void install(ClassLoader cl) throws Throwable {
        load();
        Conf.subscribe(k -> {
            if (k != null && k.startsWith("sb_burn_in")) {
                MAIN.post(() -> {
                    Bg bg = wBg.get();
                    if (bg != null && bg.isAttachedToWindow()) bg.setBurnIn(true);
                });
            }
            if (k != null && k.startsWith("sb_capsule")) { // 参数包开关切换时以代表键 sb_capsule_tint 通知
                MAIN.post(() -> {
                    load();
                    refresh();
                });
            }
        });
        mSetMaterial = optMethod("setMaterial", int.class, int.class);
        mRegion = optMethod("setMaterialRegion", RectF.class, float.class);
        mClear = optMethod("clearMaterial");
        mAlpha = optMethod("setMaterialAlpha", float.class);
        mFps = optMethod("setMaterialFPS", int.class);
        mGlass = optMethod("setGlassEffectCustomized", float.class, float.class);
        mLight = optMethod("setGlassEffectInnerStrokeLight",
                int.class, float.class, float.class, float.class, float.class, int.class, float.class);
        for (Method m : View.class.getMethods()) {
            if (m.getName().equals("setMaterialCustomized") && m.getParameterCount() == 13) {
                mCustom13 = m;
                break;
            }
        }
        try {
            for (Method m : cl.loadClass(DARK).getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (m.getName().equals("getTint") && p.length == 3 && p[1] == View.class && p[2] == int.class) mGetTint = m;
                else if (m.getName().equals("isInAreas") && p.length == 2 && p[1] == View.class) mInAreas = m;
            }
        } catch (Throwable t) {
            Log.w(TAG, "sb capsule: DarkIconDispatcher helpers unavailable", t);
        }

        Class<?> sic = cl.loadClass(SIC);
        fIgnored = findField(sic, "mIgnoredSlots");
        if (fIgnored == null) throw new NoSuchFieldException("StatusIconContainer.mIgnoredSlots");
        fIsland = findField(sic, "mAtomIslandWidth"); // BlockableLinearLayout：原子岛当前宽度（以挖孔为中心）
        fAvoidTx = findField(sic, "mAvoidTranslationX"); // BlockableLinearLayout：原子岛相对屏幕中心的水平偏移
        fSafetyMargin = findField(sic, "mIslandSafetyMargin"); // BlockableLinearLayout：系统原子岛避让安全间距
        fLayoutStates = findField(sic, "mLayoutStates");
        mGetViewState = findMethod(sic, "getViewStateFromChild", View.class);
        try {
            Class<?> iconState = cl.loadClass(SIC + "$StatusIconState");
            fStateVis = findField(iconState, "visibleState");
            fStateX = findField(iconState, "mXTranslation");
            fStateAlpha = findField(iconState, "mAlpha");
            fStateIslandAnim = findField(iconState, "islandAnimationStatus");
        } catch (Throwable t) {
            Log.w(TAG, "sb capsule: StatusIconState fields unavailable", t);
        }
        try {
            Class<?> disp = cl.loadClass("com.android.systemui.statusbar.StatusIconDisplayable");
            mIconVisible = disp.getMethod("isIconVisible");
            mSlot = disp.getMethod("getSlot");
        } catch (Throwable t) {
            Log.w(TAG, "sb capsule: icon helpers unavailable", t);
        }

        Method fin = cl.loadClass(PSBV).getDeclaredMethod("onFinishInflate");
        module.hook(fin).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object r = chain.proceed();
            try {
                attach((View) chain.getThisObject());
            } catch (Throwable t) {
                Log.w(TAG, "sb capsule attach failed", t);
            }
            return r;
        });
        try {
            Method keyguardInflate = cl.loadClass(KEYGUARD_BAR).getDeclaredMethod("onFinishInflate");
            module.hook(keyguardInflate).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                attachKeyguard((View) chain.getThisObject(), sic);
                return r;
            });
        } catch (Throwable t) {
            Log.w(TAG, "sb capsule: keyguard status bar unavailable", t);
        }

        // 测量前补回忽略槽位：系统 addIgnoredSlots$1 会先清空集合
        Method measure = sic.getDeclaredMethod("onMeasure", int.class, int.class);
        module.hook(measure).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object v = chain.getThisObject();
            if (v == wIcons.get()) syncIgnored((ViewGroup) v, on, shouldHideNativeSpeedTop(), mergesVpn(wCap.get()), added, false);
            else if (keyguardBar != null) keyguardBar.beforeMeasure(v);
            return chain.proceed();
        });

        // 原子岛宽度/状态由系统原生 AIDL 同步进 BlockableLinearLayout，变更时立即重新计算右侧挤压档位
        try {
            Method onWidth = findMethod(sic, "onIslandWidthChangedListener", float.class, float.class, String.class);
            if (onWidth != null) {
                module.hook(onWidth).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    if (on && chain.getThisObject() == wIcons.get()) onIslandBoundsChanged();
                    return r;
                });
            }
            Method onState = findMethod(sic, "onStateChanged", int.class, int.class);
            if (onState != null) {
                module.hook(onState).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    if (on && chain.getThisObject() == wIcons.get()) onIslandBoundsChanged();
                    return r;
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "sb capsule: island listener hooks unavailable", t);
        }

        // 左侧通知图标避让同步：原子岛胶囊向左伸展（avoidTx < 0）时，直板机原生 NotificationIconContainer
        // 仅按居中对称宽度 mAtomIslandWidth 计算左缘，未叠加 avoidTx；此处按有效对称宽 w - 2*tx 修正左缘避让。
        try {
            Class<?> notiCls = cl.loadClass(NOTI_ICONS);
            Method notiWidth = findMethod(notiCls, "onIslandWidthChangedListener", float.class, float.class, String.class);
            if (notiWidth != null) {
                module.hook(notiWidth).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object self = chain.getThisObject();
                    if (on && self == wNotiIcons.get()
                            && chain.getArg(0) instanceof Float && chain.getArg(1) instanceof Float) {
                        float w = (Float) chain.getArg(0);
                        float tx = (Float) chain.getArg(1);
                        if (w > 0.5f && tx < -1f && ((View) self).getLayoutDirection() != View.LAYOUT_DIRECTION_RTL) {
                            return chain.proceed(new Object[]{w - 2f * tx, tx, chain.getArg(2)});
                        }
                    }
                    return chain.proceed();
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "sb capsule: left notification island hook unavailable", t);
        }

        // 优先级 1：原子岛挤压时先让步隐藏 statusIcons 中的次要原生图标（早于温度/网速/时间）
        try {
            Method calcTrans = findMethod(sic, "calculateIconTranslations");
            if (calcTrans != null) {
                module.hook(calcTrans).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    if (on && chain.getThisObject() == wIcons.get()) {
                        applyIconPriorityYield((ViewGroup) chain.getThisObject());
                    }
                    if (on && style == IosLayout.STYLE) {
                        ViewGroup icons = (ViewGroup) chain.getThisObject();
                        Cap cap = icons == wIcons.get() ? wCap.get()
                                : keyguardBar != null && icons == keyguardBar.icons.get() ? keyguardBar.cap.get() : null;
                        if (cap != null) cap.updateNativeInset(icons);
                    }
                    return r;
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "sb capsule: calculateIconTranslations hook unavailable", t);
        }

        Method clockVis = cl.loadClass(CLOCK).getDeclaredMethod("setVisibility", int.class);
        module.hook(clockVis).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            if (chain.getThisObject() != wClock.get() || !(chain.getArg(0) instanceof Integer)) return chain.proceed();
            int want = (Integer) chain.getArg(0);
            if (!selfSet) clockWant = want;
            if (on && hideClock && want != View.GONE) return chain.proceed(new Object[]{View.GONE});
            return chain.proceed();
        });

        Method dk = cl.loadClass(BATTERY).getDeclaredMethod("onDarkChanged", ArrayList.class, float.class, int.class);
        module.hook(dk).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object r = chain.proceed();
            Cap cap = wCap.get();
            if (keyguardBar != null && chain.getThisObject() == keyguardBar.battery.get()
                    && chain.getArg(2) instanceof Integer color) {
                keyguardBar.setColor(color);
            }
            if (cap != null && chain.getThisObject() == wBattery.get()
                    && chain.getArg(1) instanceof Float && chain.getArg(2) instanceof Integer) {
                Object areas = chain.getArg(0);
                float f = (Float) chain.getArg(1);
                int c = (Integer) chain.getArg(2);
                try {
                    if (mGetTint != null) c = (Integer) mGetTint.invoke(null, areas, cap, c);
                    if (mInAreas != null && !Boolean.TRUE.equals(mInAreas.invoke(null, areas, cap))) f = 0f;
                } catch (Throwable ignored) {
                }
                setDark(c, f);
            }
            return r;
        });
        Log.i(TAG, "sb capsule hooks installed, on=" + on + " custom13=" + (mCustom13 != null)
                + " tint=" + (mGetTint != null) + "/" + (mInAreas != null));
    }

    private void load() {
        on = flag("sb_capsule", true);
        glassOn = flag("sb_capsule_bg", false);
        hideClock = flag("sb_capsule_clock_hide", false);
        showSpeed = flag("sb_capsule_speed", true);
        String ss = Conf.get(PROP_SPEED_STYLE, SPEED_CUSTOM).trim();
        speedStyle = SPEED_NATIVE.equals(ss) ? SPEED_NATIVE : SPEED_CUSTOM;
        drain = SbGlyph.Drain.read(Conf.get("persist.land.sb_capsule_drain", "AUTO"));
        showTemp = flag("sb_capsule_temp", true);
        colorful = flag("sb_capsule_color", false);
        mergeVpn = flag("sb_capsule_merge_vpn", false);
        String t = Conf.get("persist.land.sb_capsule_tone", "auto").trim();
        tone = "dark".equals(t) || "light".equals(t) ? t : "auto";
        style = SbGlyph.style(Conf.get("persist.land.sb_capsule_style", "1"));
        if (!on || style != IosLayout.STYLE) iosFailed = false;
        if (iosFailed) on = false;
        if (style == IosLayout.STYLE) {
            ios = new IosLayout(Conf::get);
            showSpeed &= ios.readouts;
            showTemp &= ios.readouts;
        }
        wifiStyle = SbWifiGeometry.Style.read(Conf.get(SbWifiGeometry.PROP_STYLE, "ROUNDED"));
        layout = style == 4 ? SbGlyph.Layout.read(Conf::get) : null;
        showOnKeyguard = flag("sb_capsule_keyguard", false);
        showDualWifi = flag("sb_capsule_dual_wifi", true);
        centerAnchor = flag("sb_capsule_center", false);
        centerOffset = num("sb_capsule_offset", 0f, -16f, 16f);
        iconGapDp = num("sb_capsule_gap", GAP_DEFAULT, GAP_MIN, GAP_MAX);
        hDp = num("sb_capsule_h", 32f, 20f, 48f);
        ringDp = num("sb_capsule_ring", 32f, 10f, 35f);
        textK = num("sb_capsule_text", 1f, 0.6f, 1.4f);
        ringWK = num("sb_capsule_ring_w", 1f, 0.5f, 1.6f);
        dotK = num("sb_capsule_dot_w", 1f, 0.5f, 1.6f);
        tint =num("sb_capsule_tint", 0f, 0f, 1f);
        blur = num("sb_capsule_blur", 0f, 0f, 0.3f);
        sat = num("sb_capsule_sat", 20f, 0f, 60f);
        alpha = num("sb_capsule_alpha", 1f, 0f, 1f);
        refr = num("sb_capsule_refr", 300f, 0f, 300f);
        refrR = num("sb_capsule_refr_r", 24f, 0f, 120f);
        light = num("sb_capsule_light", 0.5f, 0f, 1f);
        lightW = num("sb_capsule_light_w", 2f, 0f, 8f);
    }

    private static boolean flag(String key, boolean def) {
        return !"0".equals(Conf.get("persist.land." + key, def ? "1" : "0").trim());
    }

    private static float num(String key, float def, float min, float max) {
        return SbGlyph.number(Conf.get("persist.land." + key, String.valueOf(def)), def, min, max);
    }

    private boolean useNativeSpeed() {
        return showSpeed && SPEED_NATIVE.equals(speedStyle);
    }

    private boolean useCustomSpeed() {
        return showSpeed && !SPEED_NATIVE.equals(speedStyle);
    }

    private boolean shouldHideNativeSpeedTop() {
        return !useNativeSpeed() || nativeSpeedYielded;
    }

    private static int squeezeRank(int tier, boolean nativeYield, boolean nativeMode) {
        if (!nativeMode) return tier;
        return tier > TIER_FULL ? tier + 1 : (nativeYield ? 1 : 0);
    }

    private int currentSqueezeRank() {
        return squeezeRank(squeezeTier, nativeSpeedYielded, useNativeSpeed());
    }

    private boolean lightTone() {
        String t = tone;
        if ("light".equals(t)) return true;
        if ("dark".equals(t)) return false;
        return dark > 0.5f;
    }

    private void setDark(int color, float d) {
        boolean flip = (dark > 0.5f) != (d > 0.5f);
        fg = color;
        dark = d;
        Cap cap = wCap.get();
        if (cap != null) cap.invalidate();
        Bg bg = wBg.get();
        if (bg != null && flip && "auto".equals(tone)) bg.applyMaterial(true);
    }

    // ---------------- 挂载与原生图标 ----------------

    private void attach(View psbv) {
        if (wPsbv.get() == psbv) return;
        Resources res = psbv.getResources();
        iconStateTag = res.getIdentifier("status_bar_view_state_tag", "id", SYSUI);
        int idSys = res.getIdentifier("system_icons", "id", SYSUI);
        int idIcons = res.getIdentifier("statusIcons", "id", SYSUI);
        int idBattery = res.getIdentifier("battery", "id", SYSUI);
        int idClock = res.getIdentifier("clock", "id", SYSUI);
        View sys = idSys == 0 ? null : psbv.findViewById(idSys);
        View icons = idIcons == 0 ? null : psbv.findViewById(idIcons);
        View bat = idBattery == 0 ? null : psbv.findViewById(idBattery);
        ViewParent parent = sys == null ? null : sys.getParent();
        if (!(sys instanceof LinearLayout) || !(icons instanceof ViewGroup) || bat == null
                || !(parent instanceof RelativeLayout) || !(psbv instanceof android.widget.FrameLayout)) {
            Log.w(TAG, "sb capsule: status bar layout not recognized, sys=" + sys + " icons=" + icons
                    + " battery=" + bat + " parent=" + parent);
            return;
        }
        LinearLayout ll = (LinearLayout) sys;
        Bg previous = wBg.get();
        if (previous != null) previous.setBurnIn(false);
        iosClock.restore();

        Context ctx = psbv.getContext();
        Cap cap = new Cap(ctx, false);
        ll.addView(cap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(psbv, CONTENT_DP)));
        // 玻璃挂在 PhoneStatusBarView（FrameLayout）最底层、横向铺满：RelativeLayout 会把子视图高度限制在自身高度，
        // 玻璃就比内容矮。区域按窗口坐标每帧计算，竖直方向与内容同一个中心
        Bg bg = new Bg(psbv, sys);
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, px(psbv, hDp), android.view.Gravity.TOP);
        ((ViewGroup) psbv).addView(bg, 0, lp);

        added.clear();
        batteryVisibility = -1;
        cancelRecover();
        squeezeTier = TIER_FULL;
        nativeSpeedYielded = false;
        lastNativeSpeedW = 0f;
        islandActive = false;
        islandEdgeScreen = Float.NaN;
        lastIslandEdge = Float.NaN;
        nativeBatteryOffsetDp = nativeBatteryRowHeightDp = Float.NaN;
        View clock = idClock == 0 ? null : psbv.findViewById(idClock);
        int idEnd = res.getIdentifier("status_bar_end_side_container", "id", SYSUI);
        View endSide = idEnd == 0 ? null : psbv.findViewById(idEnd);
        int idNoti = res.getIdentifier("notificationIcons", "id", SYSUI);
        View notiIcons = idNoti == 0 ? null : psbv.findViewById(idNoti);
        clockWant = clock != null ? clock.getVisibility() : View.VISIBLE;
        wPsbv = new WeakReference<>(psbv);
        wSys = new WeakReference<>(ll);
        wIcons = new WeakReference<>((ViewGroup) icons);
        wBattery = new WeakReference<>(bat);
        wClock = new WeakReference<>(clock);
        wEndSide = new WeakReference<>(endSide);
        wNotiIcons = new WeakReference<>(notiIcons);
        wCap = new WeakReference<>(cap);
        wBg = new WeakReference<>(bg);
        refresh();
        Log.i(TAG, "sb capsule attached");
    }

    /** 配置变化或挂载后：可见性与间距、原生图标隐藏 / 还原、材质与重绘。主线程。 */
    private void refresh() {
        if (keyguardBar != null) keyguardBar.refresh(on && showOnKeyguard);
        Cap cap = wCap.get();
        Bg bg = wBg.get();
        ViewGroup icons = wIcons.get();
        if (cap == null || bg == null || icons == null) return;
        cancelRecover();
        cap.syncClipping(on);
        cap.setVisibility(on ? View.VISIBLE : View.GONE);
        bg.setVisibility(on ? View.VISIBLE : View.GONE);
        if (!on) {
            squeezeTier = TIER_FULL;
            nativeSpeedYielded = false;
            lastNativeSpeedW = 0f;
            islandActive = false;
            islandEdgeScreen = Float.NaN;
            lastIslandEdge = Float.NaN;
            cap.setTranslationX(0f);
            cap.setSqueezeTier(TIER_FULL, false);
        } else if (!useNativeSpeed()) {
            nativeSpeedYielded = false;
        }
        ViewGroup.LayoutParams p = cap.getLayoutParams();
        if (p instanceof LinearLayout.LayoutParams) {
            int m = on ? px(cap, iconGapDp) : 0;
            if (((LinearLayout.LayoutParams) p).getMarginStart() != m) {
                ((LinearLayout.LayoutParams) p).setMarginStart(m);
                cap.setLayoutParams(p);
            }
        }
        syncHeight();
        syncBattery();
        View clock = wClock.get();
        updateIosClock(clock);
        if (clock != null) {
            selfSet = true;
            try {
                clock.setVisibility(on && hideClock ? View.GONE : clockWant);
            } finally {
                selfSet = false;
            }
        }
        syncIgnored(icons, on, shouldHideNativeSpeedTop(), mergesVpn(wCap.get()), added, true);
        cap.reload();
        if (on) syncSqueeze(true);
        else icons.requestLayout();
        bg.applyMaterial(true);
    }

    private void disableIos(RuntimeException error) {
        if (iosFailed) return;
        iosFailed = true;
        on = false;
        Log.e(TAG, "iOS row disabled, restoring native status bar", error);
        MAIN.post(this::refresh);
    }

    private void updateIosClock(View clock) {
        try {
            iosClock.apply(clock, on && style == IosLayout.STYLE && !hideClock ? ios : null);
        } catch (RuntimeException error) {
            Log.w(TAG, "Optional clock styling unavailable", error);
        }
    }

    /** 玻璃长胶囊高度（px）：设定值，最多到状态栏高度减上下各 1dp。 */
    private int capPx() {
        return fitPx(hDp);
    }

    /** 内容（文字与圆环）高度（px）：固定 CONTENT_DP，最多到状态栏高度减上下各 1dp。 */
    private int contentPx() {
        return fitPx(CONTENT_DP);
    }

    private int fitPx(float dp) {
        View sys = wSys.get(), ps = wPsbv.get();
        if (sys == null) return 0;
        int want = px(sys, dp);
        if (ps == null || ps.getHeight() == 0) return want;
        return Math.max(px(sys, 10), Math.min(want, ps.getHeight() - 2 * px(sys, 1)));
    }

    /** 锚定时跟随原生图标内容中轴；关闭时沿用官方的状态栏边界限制。 */
    private void alignAll() {
        Cap cap = wCap.get();
        Bg bg = wBg.get();
        View sys = wSys.get(), ps = wPsbv.get();
        if (cap == null || bg == null || sys == null || ps == null || !sys.isAttachedToWindow()) return;
        if (cap.getHeight() <= 0 || bg.getHeight() <= 0) return;
        sys.getLocationOnScreen(locA);
        ps.getLocationOnScreen(locB);
        // Cap 已继承 status_bar_contents 的平移。边界也要一起移动，否则满高内容会被夹回原位。
        float dy = bg.contentsY();
        float barTop = locB[1] + dy;
        float c = locA[1] + sys.getHeight() / 2f;
        if (centerAnchor) {
            float rowCy = paddedCenterY(sys);
            float batteryCy = nativeContentCenter(wBattery.get(), 0);
            float density = sys.getResources().getDisplayMetrics().density;
            if (!Float.isFinite(batteryCy) && Float.isFinite(nativeBatteryOffsetDp)
                    && Math.abs(sys.getHeight() / density - nativeBatteryRowHeightDp) < .5f) {
                batteryCy = rowCy + nativeBatteryOffsetDp * density;
            }
            float anchored = SbAlignment.anchorCenter(nativeIconsCenter(wIcons.get()), batteryCy,
                    nativeContentCenter(wClock.get(), 0), rowCy, paddedCenterY(ps) + dy);
            if (Float.isFinite(anchored)) c = anchored;
        }
        float manualOffset = px(ps, SbAlignment.offsetDp(centerAnchor, centerOffset));
        float bgTarget = SbAlignment.targetCenter(centerAnchor, c, barTop, ps.getHeight(),
                bg.getHeight(), px(sys, 1), manualOffset);
        alignY(bg, bgTarget);
        float capTarget = SbAlignment.targetCenter(centerAnchor, c, barTop, ps.getHeight(),
                cap.getHeight(), 0f, manualOffset);
        alignY(cap, capTarget);
        // 官方模式的单行读数继续使用时钟基线；锚定时文字随内容一起微调。
        float baseline = Float.NaN;
        if (!centerAnchor && cap.isSingleLineSmallReadout()) {
            View clock = wClock.get();
            if (clock != null && clock.isShown() && clock.getHeight() > 0) {
                int clockBaseline = clock.getBaseline();
                if (clockBaseline >= 0) {
                    clock.getLocationOnScreen(locA);
                    cap.getLocationOnScreen(locB);
                    baseline = locA[1] - locB[1] + clockBaseline;
                }
            }
        }
        cap.setReadoutBaseline(baseline);
    }

    // ---------------- 原子岛挤压避让 ----------------

    private void cancelRecover() {
        pendingRecoverRank = -1;
        MAIN.removeCallbacks(recoverTick);
    }

    /** 原子岛宽度或状态变化时立即触发挤压重算（与 SystemUI 原生 AIDL 回调同帧）。 */
    private void onIslandBoundsChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            syncSqueeze(false);
        } else {
            MAIN.post(() -> {
                if (on) syncSqueeze(false);
            });
        }
    }

    /**
     * 计算右侧安全区可用宽度，并按优先级决定挤压隐藏档位：
     *   1. 次要系统状态图标（statusIcons 中与原子岛冲突的图标，以及进入读数隐藏档位后的全部次要图标）；
     *   2. 电池温度（TIER_NO_TEMP）；
     *   3. 网速（TIER_NO_SPEED）；
     *   4. 右侧时间（TIER_RING_ONLY）；
     *   5. 圆环保持原大小。iOS 样式先收起网络槽，空间仍不足再等比缩放。
     * 空间收窄时立即降级，空间恢复时带 RECOVER_HYST_DP 空间回滞与 RECOVER_DELAY_MS 时间防抖。
     * 返回 true 表示档位变更并请求了 Cap 重新布局（本帧跳过绘制，避免重叠闪烁）。
     */
    private boolean syncSqueeze(boolean allowRecoverNow) {
        if (!on) return false;
        Cap cap = wCap.get();
        ViewGroup sys = wSys.get();
        ViewGroup icons = wIcons.get();
        View ps = wPsbv.get();
        if (cap == null || sys == null || icons == null || ps == null || !ps.isAttachedToWindow()) return false;
        if (ps.getWidth() <= 0 || (sys.getWidth() <= 0 && style != IosLayout.STYLE)) return false;

        View endRef = wEndSide.get();
        if (endRef == null || endRef.getWidth() <= 0) endRef = sys;

        ps.getLocationOnScreen(locB);
        endRef.getLocationOnScreen(locA);
        Bg bg = wBg.get();
        float barLeft = locB[0] + (bg == null ? 0f : bg.contentsX());
        float endLeft0 = locA[0] - endRef.getTranslationX();
        float endRight0 = endLeft0 + endRef.getWidth();
        boolean rtl = sys.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;

        // A wrap-content row reflects our last tier, so it cannot serve as the recovery budget.
        if (style == IosLayout.STYLE && endRef == sys) {
            float center = barLeft + ps.getWidth() / 2f;
            if (rtl) endRight0 = center;
            else endLeft0 = center;
        }
        float safeLeft = Math.max(barLeft + ps.getPaddingLeft(), endLeft0);
        float safeRight = Math.min(barLeft + ps.getWidth() - ps.getPaddingRight(), endRight0);

        float islandW = readFloat(icons, fIsland, 0f);
        float avoidTx = readFloat(icons, fAvoidTx, 0f);
        float sysMargin = readFloat(icons, fSafetyMargin, 0f);
        boolean active = islandW > 0.5f;
        float edge = Float.NaN;
        float availW;
        if (active) {
            float gap = Math.max(sysMargin, px(ps, ISLAND_GAP_DP));
            float screenCenter = ps.getResources().getDisplayMetrics().widthPixels / 2f;
            float adjustment = bg == null ? 0f : bg.islandAdjustment(rtl);
            if (!rtl) {
                edge = screenCenter + islandW / 2f + avoidTx + gap;
                availW = Math.max(0f, safeRight - Math.max(safeLeft, edge - adjustment));
            } else {
                edge = screenCenter - islandW / 2f + avoidTx - gap;
                availW = Math.max(0f, Math.min(safeRight, edge - adjustment) - safeLeft);
            }
        } else {
            availW = Math.max(0f, safeRight - safeLeft);
        }

        boolean edgeChanged = active != islandActive
                || (active && (Float.isNaN(lastIslandEdge) || Math.abs(edge - lastIslandEdge) > 0.5f));
        islandActive = active;
        islandEdgeScreen = edge;

        int h = cap.getHeight() > 0 ? cap.getHeight() : contentPx();
        if (h <= 0) return false;
        cap.ensureTierWidths(h);
        float gapPx = px(cap, iconGapDp);
        // A negative margin can overlap the system icons, but cannot enlarge the island's safe area.
        float capBudget = active && style == IosLayout.STYLE
                ? SbAlignment.islandBudget(availW, gapPx) : Math.max(0f, availW - gapPx);
        boolean limitChanged = cap.limitIosWidth(active ? capBudget : Float.POSITIVE_INFINITY);

        boolean nativeMode = useNativeSpeed();
        View nativeSpeedView = nativeMode ? findNativeSpeedChild(icons) : null;
        boolean nativeSpeedPresent = nativeSpeedView != null
                && (iconVisibleOf(nativeSpeedView) || (nativeSpeedYielded && lastNativeSpeedW > 0f));
        float nativeNeedW = nativeSpeedPresent ? measureNativeSpeedWidth(icons, nativeSpeedView) : 0f;
        float tier0W = cap.tierWidth(TIER_FULL);

        int capTierDown = cap.pickTier(capBudget);
        boolean yieldDown = nativeMode && (capTierDown > TIER_FULL
                || (active && nativeSpeedPresent && tier0W + nativeNeedW + gapPx > availW + 0.5f));
        int curRank = squeezeRank(squeezeTier, nativeSpeedYielded, nativeMode);
        int downRank = squeezeRank(capTierDown, yieldDown, nativeMode);

        int nextTier = squeezeTier;
        boolean nextNativeYield = nativeMode && nativeSpeedYielded;
        if (downRank > curRank) {
            cancelRecover();
            nextTier = capTierDown;
            nextNativeYield = yieldDown;
        } else if (downRank < curRank) {
            float hyst = active ? px(ps, RECOVER_HYST_DP) : 0f;
            float availUp = Math.max(0f, availW - hyst);
            int capTierUp = cap.pickTier(Math.max(0f, capBudget - hyst));
            boolean yieldUp = nativeMode && (capTierUp > TIER_FULL
                    || (active && nativeSpeedPresent && tier0W + nativeNeedW + gapPx > availUp + 0.5f));
            int upRank = squeezeRank(capTierUp, yieldUp, nativeMode);
            if (upRank < curRank) {
                if (allowRecoverNow) {
                    cancelRecover();
                    nextTier = capTierUp;
                    nextNativeYield = yieldUp;
                } else if (pendingRecoverRank != upRank) {
                    pendingRecoverRank = upRank;
                    MAIN.removeCallbacks(recoverTick);
                    MAIN.postDelayed(recoverTick, RECOVER_DELAY_MS);
                }
            } else {
                cancelRecover();
            }
        } else {
            cancelRecover();
        }

        boolean tierChanged = nextTier != squeezeTier;
        boolean nativeYieldChanged = nextNativeYield != nativeSpeedYielded;
        if (tierChanged) {
            squeezeTier = nextTier;
            cap.setSqueezeTier(nextTier, true);
        }
        if (nativeYieldChanged) {
            nativeSpeedYielded = nextNativeYield;
            syncIgnored(icons, on, shouldHideNativeSpeedTop(), mergesVpn(wCap.get()), added, true);
        }
        if (tierChanged || nativeYieldChanged || edgeChanged) {
            lastIslandEdge = active ? edge : Float.NaN;
            if (!icons.isLayoutRequested()) icons.requestLayout();
            if (bg != null) bg.invalidate();
        }
        return limitChanged || (tierChanged && cap.isLayoutRequested()) || (nativeYieldChanged && icons.isLayoutRequested());
    }

    /**
     * 在 StatusIconContainer.calculateIconTranslations() 之后执行：
     * - 优先级 1：次要非网速图标优先让步；
     * - 优先级 2（原生网速模式）：原生 network_speed 在电池温度之前让步（由 nativeSpeedYielded 驱动）；
     * - 当 Cap 已隐藏任一读数（squeezeTier > 0）或 nativeSpeedYielded 为 true 时，隐藏 statusIcons 中的全部图标。
     */
    private void applyIconPriorityYield(ViewGroup icons) {
        if (fLayoutStates == null || fStateVis == null || fStateX == null) return;
        if (squeezeTier == TIER_FULL && !nativeSpeedYielded && !islandActive) return;
        List<?> states;
        try {
            Object raw = fLayoutStates.get(icons);
            if (!(raw instanceof List<?>)) return;
            states = (List<?>) raw;
        } catch (Throwable t) {
            return;
        }
        int n = states.size();
        if (n == 0) return;
        icons.getLocationOnScreen(locA);
        float iconsLeft0 = locA[0] - icons.getTranslationX();
        boolean rtl = icons.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        Bg bg = wBg.get();
        if (bg != null) iconsLeft0 += bg.islandAdjustment(rtl);
        boolean hideAll = squeezeTier > TIER_FULL || nativeSpeedYielded;
        boolean checkEdge = !hideAll && islandActive && !Float.isNaN(islandEdgeScreen);
        // Do not drop the native VPN fallback as a secondary icon.
        Object vpnState = null;
        if (mergeVpn && !mergesVpn(wCap.get())) {
            for (int i = 0; i < icons.getChildCount(); i++) {
                View child = icons.getChildAt(i);
                if (SLOT_VPN.equals(slotOf(child))) {
                    vpnState = viewStateOf(icons, child);
                    break;
                }
            }
        }
        Object netSpeedState = null;
        boolean yieldMinorBeforeSpeed = false;
        if (checkEdge && useNativeSpeed()) {
            View netSpeedView = findNativeSpeedChild(icons);
            if (netSpeedView != null) {
                netSpeedState = viewStateOf(icons, netSpeedView);
                if (netSpeedState != null) {
                    try {
                        if (fStateVis.getInt(netSpeedState) == ICON_STATE_HIDDEN) {
                            yieldMinorBeforeSpeed = true;
                        } else {
                            float sx = fStateX.getFloat(netSpeedState);
                            yieldMinorBeforeSpeed = rtl
                                    ? (iconsLeft0 + sx > islandEdgeScreen)
                                    : (iconsLeft0 + sx < islandEdgeScreen);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        try {
            for (int i = 0; i < n; i++) {
                Object st = states.get(i);
                if (st == null || st == vpnState) continue;
                if (fStateVis.getInt(st) == ICON_STATE_HIDDEN) continue;
                boolean isNetSpeed = netSpeedState != null && st == netSpeedState;
                boolean yield = hideAll;
                if (!yield && checkEdge) {
                    if (!isNetSpeed && yieldMinorBeforeSpeed) {
                        yield = true;
                    } else {
                        float x = fStateX.getFloat(st);
                        yield = rtl ? (iconsLeft0 + x > islandEdgeScreen) : (iconsLeft0 + x < islandEdgeScreen);
                    }
                }
                if (yield) {
                    fStateVis.setInt(st, ICON_STATE_HIDDEN);
                    if (fStateAlpha != null) fStateAlpha.setFloat(st, 0f);
                    if (fStateIslandAnim != null) fStateIslandAnim.setInt(st, 0);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private String slotOf(View child) {
        if (child == null || mSlot == null) return null;
        try {
            Object s = mSlot.invoke(child);
            return s instanceof String ? (String) s : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean iconVisibleOf(View child) {
        if (child == null) return false;
        if (mIconVisible != null) {
            try {
                return Boolean.TRUE.equals(mIconVisible.invoke(child));
            } catch (Throwable ignored) {
            }
        }
        return child.getVisibility() == View.VISIBLE;
    }

    private View findNativeSpeedChild(ViewGroup icons) {
        if (icons == null) return null;
        for (int i = 0, n = icons.getChildCount(); i < n; i++) {
            View ch = icons.getChildAt(i);
            if (SLOT_NETWORK_SPEED.equals(slotOf(ch))) return ch;
        }
        return null;
    }

    private float measureNativeSpeedWidth(ViewGroup icons, View child) {
        if (child != null) {
            int w = child.getWidth() > 0 ? child.getWidth() : child.getMeasuredWidth();
            if (w > 0) {
                int extra = 0;
                ViewGroup.LayoutParams lp = child.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    extra = mlp.leftMargin + mlp.rightMargin;
                }
                lastNativeSpeedW = w + extra + px(icons, 4f);
                return lastNativeSpeedW;
            }
        }
        return lastNativeSpeedW > 0f ? lastNativeSpeedW : px(icons, 36f);
    }

    private Object viewStateOf(ViewGroup icons, View child) {
        if (child == null) return null;
        if (iconStateTag != 0) {
            Object state = child.getTag(iconStateTag);
            if (state != null) return state;
        }
        if (mGetViewState == null) return null;
        try {
            Object target = Modifier.isStatic(mGetViewState.getModifiers()) ? null : icons;
            return mGetViewState.invoke(target, child);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static float readFloat(Object obj, Field f, float def) {
        if (obj == null || f == null) return def;
        try {
            Object v = f.get(obj);
            if (v instanceof Number) {
                float val = ((Number) v).floatValue();
                return Float.isFinite(val) ? val : def;
            }
        } catch (Throwable ignored) {
        }
        return def;
    }

    private void alignY(View v, float target) {
        if (!(v.getParent() instanceof View)) return;
        ((View) v.getParent()).getLocationOnScreen(locA);
        float ty = target - (locA[1] + v.getTop() + v.getHeight() / 2f);
        if (Math.abs(v.getTranslationY() - ty) > 0.5f) v.setTranslationY(ty);
    }

    /** 两个视图的布局高度跟随 capPx，玻璃用负外边距抵消状态栏左右内边距以铺满全宽；有变化时返回 true（本帧跳过绘制）。 */
    private boolean syncHeight() {
        int h = capPx();
        if (h <= 0) return false;
        boolean changed = false;
        Bg bg = wBg.get();
        View ps = wPsbv.get();
        if (bg != null && ps != null && bg.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mp = (ViewGroup.MarginLayoutParams) bg.getLayoutParams();
            int l = -ps.getPaddingLeft(), r = -ps.getPaddingRight();
            if (mp.leftMargin != l || mp.rightMargin != r) {
                mp.leftMargin = l;
                mp.rightMargin = r;
                bg.setLayoutParams(mp);
                changed = true;
            }
        }
        changed |= syncViewHeight(wCap.get(), contentPx()); // 内容高度固定，玻璃高度可调
        changed |= syncViewHeight(bg, h);
        return changed;
    }

    private static boolean syncViewHeight(View v, int height) {
        if (v == null) return false;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp == null || lp.height == height) return false;
        lp.height = height;
        v.setLayoutParams(lp);
        return true;
    }

    private void syncBattery() {
        View bat = wBattery.get();
        if (bat == null) return;
        if (on) {
            if (bat.getVisibility() != View.GONE) {
                batteryVisibility = bat.getVisibility();
                View sys = wSys.get();
                float cy = nativeContentCenter(bat, 0), rowCy = paddedCenterY(sys);
                if (Float.isFinite(cy) && Float.isFinite(rowCy)) {
                    float density = sys.getResources().getDisplayMetrics().density;
                    nativeBatteryOffsetDp = (cy - rowCy) / density;
                    nativeBatteryRowHeightDp = sys.getHeight() / density;
                }
                bat.setVisibility(View.GONE);
            }
        } else if (batteryVisibility != -1) {
            if (bat.getVisibility() == View.GONE) bat.setVisibility(batteryVisibility);
            batteryVisibility = -1;
        }
    }

    private boolean mergesVpn(Cap cap) {
        return cap != null && cap.vpnPaintedNet == cap.net && canTintVpn(cap);
    }

    private boolean canTintVpn(Cap cap) {
        return on && mergeVpn && cap.isAttachedToWindow() && cap.isShown()
                && cap.vpnTransport == cap.net && cap.getHeight() > 0 && cap.getWidth() > 0
                && SbGlyph.hasVpnIndicator(style, layout, cap.net, cap.airplane ? "" : cap.cellType());
    }


    @SuppressWarnings("unchecked")
    private void syncIgnored(ViewGroup icons, boolean hide, boolean hideSpeed, boolean hideVpn,
                             Set<String> added, boolean relayout) {
        Set<String> set;
        try {
            set = (Set<String>) fIgnored.get(icons);
        } catch (Throwable t) {
            return;
        }
        if (set == null) return;
        boolean changed = false;
        if (hide) {
            for (String s : HIDE_NETWORK) {
                if (set.add(s)) {
                    added.add(s);
                    changed = true;
                }
            }
            if (hideSpeed && set.add(SLOT_NETWORK_SPEED)) {
                added.add(SLOT_NETWORK_SPEED);
                changed = true;
            } else if (!hideSpeed && added.remove(SLOT_NETWORK_SPEED)) {
                changed |= set.remove(SLOT_NETWORK_SPEED);
            }
            if (hideVpn) {
                if (set.add(SLOT_VPN)) {
                    added.add(SLOT_VPN);
                    changed = true;
                }
            } else if (added.remove(SLOT_VPN)) {
                changed |= set.remove(SLOT_VPN);
            }
        } else if (!added.isEmpty()) {
            for (String s : added) changed |= set.remove(s);
            added.clear();
        }
        if (changed && relayout) {
            icons.requestLayout();
            icons.invalidate();
        }
    }

    private void attachKeyguard(View header, Class<?> iconContainerClass) {
        Resources res = header.getResources();
        iconStateTag = res.getIdentifier("status_bar_view_state_tag", "id", SYSUI);
        View row = header.findViewById(res.getIdentifier("system_icons", "id", SYSUI));
        View icons = header.findViewById(res.getIdentifier("statusIcons", "id", SYSUI));
        View battery = header.findViewById(res.getIdentifier("battery", "id", SYSUI));
        View left = header.findViewById(res.getIdentifier("vivo_keyguard_left_status_icons", "id", SYSUI));
        if (!(row instanceof LinearLayout sys) || !iconContainerClass.isInstance(icons)
                || battery == null || battery.getParent() != sys) {
            Log.w(TAG, "sb capsule: keyguard icon layout not recognized");
            return;
        }
        if (keyguardBar != null) keyguardBar.refresh(false);
        keyguardBar = new KeyguardBar(sys, (ViewGroup) icons, battery,
                iconContainerClass.isInstance(left) ? (ViewGroup) left : null);
        keyguardBar.refresh(on && showOnKeyguard);
    }

    private final class KeyguardBar {
        private final WeakReference<LinearLayout> row;
        private final WeakReference<ViewGroup> icons, leftIcons;
        private final WeakReference<View> battery;
        private final Set<String> added = new HashSet<>(), leftAdded = new HashSet<>();
        private WeakReference<Cap> cap = new WeakReference<>(null);
        private int color = Color.WHITE;
        private int batteryVisibility = -1;

        KeyguardBar(LinearLayout row, ViewGroup icons, View battery, ViewGroup leftIcons) {
            this.row = new WeakReference<>(row);
            this.icons = new WeakReference<>(icons);
            this.leftIcons = new WeakReference<>(leftIcons);
            this.battery = new WeakReference<>(battery);
        }

        void refresh(boolean enabled) {
            LinearLayout parent = row.get();
            View bat = battery.get();
            ViewGroup right = icons.get(), left = leftIcons.get();
            if (parent == null || bat == null || right == null) return;
            Cap view = cap.get();
            if (enabled) {
                if (view == null) {
                    view = new Cap(parent.getContext(), true);
                    view.keyguardColor = color;
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.gravity = android.view.Gravity.CENTER_VERTICAL;
                    parent.addView(view, parent.indexOfChild(bat) + 1, lp);
                    cap = new WeakReference<>(view);
                    Log.i(TAG, "sb capsule: keyguard glyph attached");
                }
                hideBattery(bat);
                view.reload();
            } else if (view != null) {
                cap.clear();
                parent.removeView(view);
                if (batteryVisibility != -1) bat.setVisibility(batteryVisibility);
                batteryVisibility = -1;
                Log.i(TAG, "sb capsule: keyguard icons restored");
            }
            if (view != null && view.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                int margin = enabled ? px(parent, iconGapDp) : 0;
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) view.getLayoutParams();
                if (lp.getMarginStart() != margin) {
                    lp.setMarginStart(margin);
                    view.setLayoutParams(lp);
                }
            }
            boolean hideSpeed = !useNativeSpeed();
            syncIgnored(right, enabled, hideSpeed, mergesVpn(view), added, true);
            if (left != null) syncIgnored(left, enabled, hideSpeed, mergesVpn(view), leftAdded, true);
        }

        void beforeMeasure(Object container) {
            if (cap.get() == null) return;
            boolean hideSpeed = !useNativeSpeed();
            if (container == icons.get()) {
                syncIgnored((ViewGroup) container, true, hideSpeed, mergesVpn(cap.get()), added, false);
                View bat = battery.get();
                if (bat != null) hideBattery(bat);
            } else if (container == leftIcons.get()) {
                syncIgnored((ViewGroup) container, true, hideSpeed, mergesVpn(cap.get()), leftAdded, false);
            }
        }

        private void hideBattery(View bat) {
            int visibility = bat.getVisibility();
            if (batteryVisibility == -1 || visibility != View.GONE) batteryVisibility = visibility;
            if (visibility != View.GONE) bat.setVisibility(View.GONE);
        }

        void setColor(int color) {
            this.color = color;
            Cap view = cap.get();
            if (view != null && view.keyguardColor != color) {
                view.keyguardColor = color;
                view.invalidate();
            }
        }
    }

    private static int px(View v, float dp) {
        return Math.round(dp * v.getResources().getDisplayMetrics().density);
    }

    private float paddedCenterY(View view) {
        if (view == null || view.getHeight() <= 0) return Float.NaN;
        view.getLocationOnScreen(locA);
        return SbAlignment.contentCenter(locA[1], view.getHeight(), view.getPaddingTop(), view.getPaddingBottom());
    }

    private float nativeIconsCenter(ViewGroup icons) {
        if (icons == null) return Float.NaN;
        int count = 0;
        for (int i = 0; i < icons.getChildCount() && count < nativeIconCenters.length; i++) {
            View child = icons.getChildAt(i);
            String slot = slotOf(child);
            if (SLOT_NETWORK_SPEED.equals(slot) || added.contains(slot) || !iconVisibleOf(child)) continue;
            Object state = viewStateOf(icons, child);
            if (readFloat(state, fStateVis, -1f) == ICON_STATE_HIDDEN) continue;
            float center = nativeContentCenter(child, 0);
            if (Float.isFinite(center)) nativeIconCenters[count++] = center;
        }
        return SbAlignment.median(nativeIconCenters, count);
    }

    /** 使用 ImageView 的 drawable 矩阵或文字字形区域，排除视图自身不对称的留白。 */
    private float nativeContentCenter(View view, int depth) {
        if (view == null || depth > 8 || view.getVisibility() != View.VISIBLE || view.getAlpha() <= .01f
                || view.getHeight() <= 0 || view.getWidth() <= 0) return Float.NaN;
        float local = Float.NaN;
        if (view instanceof ImageView image && image.getDrawable() != null) {
            nativeBounds.set(image.getDrawable().getBounds());
            if (!nativeBounds.isEmpty()) {
                nativeImageBounds.set(nativeBounds);
                image.getImageMatrix().mapRect(nativeImageBounds);
                local = image.getPaddingTop() + nativeImageBounds.centerY() - image.getScrollY();
            }
        } else if (view instanceof TextView text && text.getBaseline() >= 0 && text.getText().length() > 0) {
            String value = text.getText().toString();
            text.getPaint().getTextBounds(value, 0, value.length(), nativeBounds);
            if (!nativeBounds.isEmpty()) local = text.getBaseline() + nativeBounds.exactCenterY() - text.getScrollY();
        } else if (view instanceof ViewGroup group) {
            float sum = 0f;
            int count = 0;
            for (int i = 0; i < group.getChildCount(); i++) {
                float center = nativeContentCenter(group.getChildAt(i), depth + 1);
                if (Float.isFinite(center)) { sum += center; count++; }
            }
            return count == 0 ? Float.NaN : sum / count;
        }
        if (!Float.isFinite(local)) return Float.NaN;
        view.getLocationOnScreen(locA);
        return locA[1] + local;
    }

    // ---------------- 玻璃背景 ----------------

    /** 垫在整个状态栏下面的玻璃长胶囊（横向铺满屏幕，左右各留 6dp，竖直中心对齐原子岛）。 */
    private final class Bg extends View {
        private static final String SHIFT_TAG = "FucSbBurnIn";
        private final View contents;
        private final SbBurnIn burnIn;
        private boolean traceShift;
        private float lastX = Float.NaN, lastY = Float.NaN;
        private final RectF region = new RectF();
        private final RectF tmpRegion = new RectF();
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean material, applied;
        private float lastAlpha = -1f;
        private final ViewTreeObserver.OnPreDrawListener pre = () -> {
            if (this != wBg.get()) return true;
            if (!on) {
                if (traceShift) tracePosition();
                return true;
            }
            syncBattery();
            if (syncHeight()) return false;
            if (syncSqueeze(false)) return false;
            alignAll();
            update();
            if (traceShift) tracePosition();
            return true;
        };

        Bg(View bar, View sys) {
            super(bar.getContext());
            int id = getResources().getIdentifier("status_bar_contents", "id", SYSUI);
            ViewParent parent = sys.getParent();
            while (parent instanceof View v && v != bar && v.getId() != id) parent = v.getParent();
            contents = id != 0 && parent instanceof View v && v != bar ? v : null;
            burnIn = bindBurnIn(bar);
            setWillNotDraw(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            setClickable(false);
            setFocusable(false);
        }

        private SbBurnIn bindBurnIn(View bar) {
            if (contents == null) return null;
            try {
                Class<?> facade = bar.getClass().getClassLoader().loadClass("com.vivo.common.utils.SystemPropertiesFacade");
                if (!Boolean.TRUE.equals(facade.getDeclaredMethod("isAmoled").invoke(null))) return null;
                return new SbBurnIn(bar, contents);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                Log.w(TAG, "sb capsule: native burn-in movement unavailable", e);
                return null;
            }
        }

        void setBurnIn(boolean attached) {
            if (!attached) setTranslationX(0f);
            if (burnIn == null) return;
            try {
                traceShift = attached && Log.isLoggable(SHIFT_TAG, Log.DEBUG);
                boolean enabled = attached && "1".equals(Conf.get(SbBurnIn.PROP_ON, "1"));
                String mode = enabled ? Conf.get(SbBurnIn.PROP_MODE, SbBurnIn.ALL).trim() : SbBurnIn.ALL;
                String selected = SbBurnIn.CUSTOM.equals(mode) ? Conf.get(SbBurnIn.PROP_PKGS, "") : "";
                if (burnIn.configure(enabled, mode, selected, contents.getTranslationX(), contents.getTranslationY())) {
                    contents.setTranslationX(0f);
                    contents.setTranslationY(0f);
                }
                if (traceShift) {
                    lastX = lastY = Float.NaN;
                    Log.d(SHIFT_TAG, "enabled=" + enabled + " mode=" + mode + " empty=" + selected.isEmpty());
                }
                if (attached) contents.invalidate();
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "sb capsule: cannot update native burn-in movement", e);
            }
        }

        /** 仅在按标签开启调试时记录位移，不记录前台应用或名单。 */
        private void tracePosition() {
            float dx = contentsX(), dy = contentsY();
            if (dx == lastX && dy == lastY) return;
            lastX = dx;
            lastY = dy;
            Cap cap = wCap.get();
            String detail = "";
            if (on && cap != null) {
                cap.getLocationOnScreen(locA);
                getLocationOnScreen(locB);
                detail = " cap=" + locA[0] + "," + locA[1] + " bg=" + locB[0] + "," + locB[1];
            }
            Log.d(SHIFT_TAG, "native=" + dx + "," + dy + " custom=" + on + detail);
        }

        float contentsX() {
            return contents == null ? 0f : contents.getTranslationX();
        }

        float contentsY() {
            return contents == null ? 0f : contents.getTranslationY();
        }

        float islandAdjustment(boolean rtl) {
            return burnIn == null ? 0f : burnIn.islandAdjustment(contentsX(), rtl);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            setBurnIn(this == wBg.get());
            getViewTreeObserver().addOnPreDrawListener(pre);
            applied = false;
            post(() -> applyMaterial(true));
        }

        @Override
        protected void onDetachedFromWindow() {
            getViewTreeObserver().removeOnPreDrawListener(pre);
            setBurnIn(false);
            cancelRecover();
            applied = false;
            material = false;
            super.onDetachedFromWindow();
        }

        /** 打开系统玻璃管线后用本模块的参数重写全部观感。 */
        void applyMaterial(boolean force) {
            if (!on || !glassOn || mSetMaterial == null || mRegion == null || !isAttachedToWindow()) {
                if (applied && mClear != null) {
                    try {
                        mClear.invoke(this);
                    } catch (Throwable ignored) {
                    }
                }
                applied = false;
                material = false;
                invalidate();
                return;
            }
            if (applied && !force) return;
            boolean lt = lightTone();
            try {
                material = Boolean.TRUE.equals(mSetMaterial.invoke(this, lt ? 409 : 411, CT));
            } catch (Throwable t) {
                material = false;
                Log.w(TAG, "sb capsule setMaterial failed", t);
            }
            applied = true;
            if (material) {
                Display d = getDisplay();
                Display.Mode mode = d == null ? null : d.getMode();
                tryInvoke(mFps, mode == null ? 120 : Math.max(30, Math.min(144, Math.round(mode.getRefreshRate()))));
                tryInvoke(mGlass, refr, refrR);
                tryInvoke(mLight, -1, light, 0f, -1f, -1f, Math.round(lightW), 0.8f);
                tryInvoke(mCustom13, blur, sat, lt ? TONE_LIGHT : TONE_DARK, tint, 0,
                        0x000000, 0f, 0, 0xFFFFFF, 0f, 0, alpha, 0); // 染色层 1 为底色，层 2 / 3 关闭
                pushRegion();
                lastAlpha = -1f;
            }
            Log.i(TAG, "sb capsule material light=" + lt + " ok=" + material);
            invalidate();
        }

        private void tryInvoke(Method m, Object... args) {
            if (m == null) return;
            try {
                m.invoke(this, args);
            } catch (Throwable t) {
                Log.w(TAG, "sb capsule " + m.getName() + " failed", t);
            }
        }

        private void pushRegion() {
            if (!material) return;
            if (region.isEmpty()) {
                tryInvoke(mRegion, new RectF(), 0f);
            } else {
                tryInvoke(mRegion, new RectF(region), region.height() / 2f);
            }
        }

        /** 自身、system_icons 与自绘内容的累计透明度：下拉面板、原子岛等让状态栏图标淡出时胶囊跟着淡出。 */
        private float effAlpha(ViewGroup sys, Cap cap) {
            float a = 1f;
            for (View v = cap; v != null; ) {
                a *= v.getAlpha();
                if (v.getVisibility() != VISIBLE) return 0f;
                ViewParent p = v.getParent();
                v = p instanceof View ? (View) p : null;
            }
            return a;
        }

        private final int[] wa = new int[2], wb = new int[2];

        /** 视图左端相对本视图的 x（窗口坐标差，含所有位移动画）。 */
        private float xOf(View v) {
            v.getLocationInWindow(wb);
            return wb[0] - wa[0];
        }

        /**
         * 每帧：
         * 1. 确保 Cap 绝不被任何父容器位移（如充电原子岛对 system_icons 的 translationX）推到状态栏安全边界之外；
         * 2. 无原子岛时玻璃区域为状态栏全宽（左右各留 6dp）；原子岛展开时玻璃区域收束到原子岛外侧的右侧内容区，
         *    与原子岛留出安全间距，避免双层液态玻璃重叠打架。
         */
        void update() {
            ViewGroup sys = wSys.get();
            Cap cap = wCap.get();
            View ps = wPsbv.get();
            if (sys == null || cap == null || ps == null || cap.visW <= 0) return;
            // 玻璃是 contents 的兄弟视图。先同步 X，再在同一坐标系内做越界修正。
            float dx = contentsX();
            if (getTranslationX() != dx) setTranslationX(dx);
            getLocationInWindow(wa);
            boolean rtl = sys.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;

            // 硬性不变量 B：绝不用正 translationX 把电池圆环顶出屏幕；若父容器向右平移导致越界则反向钳制回安全区内
            float capL0 = xOf(cap) - cap.getTranslationX();
            float clampTx;
            if (!rtl) {
                float safeRightBg = Math.max(0f, getWidth() - ps.getPaddingRight());
                clampTx = Math.min(0f, safeRightBg - (capL0 + cap.getWidth()));
            } else {
                float safeLeftBg = Math.max(0f, ps.getPaddingLeft());
                clampTx = Math.max(0f, safeLeftBg - capL0);
            }
            if (Math.abs(cap.getTranslationX() - clampTx) > 0.5f) cap.setTranslationX(clampTx);

            float m = px(this, 6);
            if (!islandActive || Float.isNaN(islandEdgeScreen)) {
                tmpRegion.set(m, 0, Math.max(m, getWidth() - m), getHeight());
            } else {
                getLocationOnScreen(locB);
                float edgeBg = islandEdgeScreen - locB[0];
                float capLeft = capL0 + clampTx;
                float capRight = capLeft + cap.getWidth();
                float padOuter = px(this, 6), padInner = px(this, 8);
                ViewGroup icons = wIcons.get();
                if (!rtl) {
                    float contentLeft = capLeft + cap.contentLeft();
                    if (squeezeTier == TIER_FULL && !nativeSpeedYielded && icons != null) {
                        for (int i = 0, n = icons.getChildCount(); i < n; i++) {
                            View ch = icons.getChildAt(i);
                            if (ch.getVisibility() == VISIBLE && ch.getAlpha() > 0.05f && ch.getWidth() > 0) {
                                float cx = xOf(ch);
                                if (cx >= edgeBg - 1f && cx < contentLeft) contentLeft = cx;
                            }
                        }
                    }
                    float r = Math.min(getWidth() - m, Math.max(capRight + padOuter, capRight));
                    float l = Math.max(edgeBg, contentLeft - padInner);
                    if (r - l < getHeight() * 0.6f) tmpRegion.setEmpty();
                    else tmpRegion.set(l, 0, r, getHeight());
                } else {
                    float contentRight = capRight - cap.contentLeft();
                    if (squeezeTier == TIER_FULL && !nativeSpeedYielded && icons != null) {
                        for (int i = 0, n = icons.getChildCount(); i < n; i++) {
                            View ch = icons.getChildAt(i);
                            if (ch.getVisibility() == VISIBLE && ch.getAlpha() > 0.05f && ch.getWidth() > 0) {
                                float cr = xOf(ch) + ch.getWidth();
                                if (cr <= edgeBg + 1f && cr > contentRight) contentRight = cr;
                            }
                        }
                    }
                    float l = Math.max(m, Math.min(capLeft - padOuter, capLeft));
                    float r = Math.min(edgeBg, contentRight + padInner);
                    if (r - l < getHeight() * 0.6f) tmpRegion.setEmpty();
                    else tmpRegion.set(l, 0, r, getHeight());
                }
            }
            float a = effAlpha(sys, cap);
            if (!tmpRegion.equals(region) || Math.abs(a - lastAlpha) > 0.004f) diag(tmpRegion, a, sys, cap);
            if (!tmpRegion.equals(region)) {
                region.set(tmpRegion);
                pushRegion();
                invalidate();
            }
            if (material) {
                if (getAlpha() != 1f) setAlpha(1f);
                if (Math.abs(a - lastAlpha) > 0.004f) {
                    lastAlpha = a;
                    tryInvoke(mAlpha, a);
                }
            } else if (Math.abs(getAlpha() - a) > 0.004f) {
                setAlpha(a);
            }
        }

        private long diagT;
        private int diagN;

        private void diag(RectF n, float a, ViewGroup sys, Cap cap) {
            long t = SystemClock.uptimeMillis();
            if (t - diagT > 1000) {
                diagT = t;
                diagN = 0;
            }
            if (++diagN > 4) return;
            if (!DEBUG) return;
            int[] o = new int[2];
            getLocationOnScreen(o);
            StringBuilder ib = new StringBuilder();
            ViewGroup ic = wIcons.get();
            if (ic != null) {
                ib.append(" icons=").append(ic.getLeft()).append('/').append(ic.getWidth()).append(" vis=").append(ic.getVisibility());
                for (int i = 0; i < ic.getChildCount(); i++) {
                    View ch = ic.getChildAt(i);
                    String sl = "?";
                    boolean iv = false;
                    try {
                        sl = String.valueOf(mSlot.invoke(ch));
                        iv = Boolean.TRUE.equals(mIconVisible.invoke(ch));
                    } catch (Throwable ignored) {
                    }
                    if (!iv && ch.getVisibility() != VISIBLE) continue;
                    ib.append(" [").append(sl).append(" iv=").append(iv).append(" v=").append(ch.getVisibility())
                            .append(" x=").append(Math.round(ch.getX())).append(" w=").append(ch.getWidth())
                            .append(" mw=").append(ch.getMeasuredWidth()).append(" a=").append(ch.getAlpha()).append(']');
                }
            }
            Log.i(TAG, "sb capsule bg" + ib + " region=" + n.toShortString() + " a=" + a + " mat=" + material
                    + " bg=" + o[0] + "," + o[1] + " " + getWidth() + "x" + getHeight() + " vis=" + getVisibility()
                    + " sys=" + sys.getLeft() + "/" + sys.getWidth() + "x" + sys.getHeight() + " a=" + sys.getAlpha()
                    + " cap=" + cap.getLeft() + "/" + cap.getWidth() + "x" + cap.getHeight() + " tx=" + cap.getTranslationX());
        }

        @Override
        protected void onDraw(Canvas c) {
            if (!on || !glassOn || material || region.isEmpty()) return;
            int a = Math.round(255 * Math.min(1f, tint * alpha + 0.15f)); // 材质不可用时的兜底底色
            fill.setColor((a << 24) | (lightTone() ? TONE_LIGHT : TONE_DARK));
            float rad = region.height() / 2f;
            c.drawRoundRect(region, rad, rad, fill);
        }
    }

    // ---------------- 自绘内容 ----------------

    private final class Cap extends View {
        private final boolean keyguard;
        private int keyguardColor = Color.WHITE;
        private final SbReadouts readouts = new SbReadouts();
        private final SbGlyph glyph = new SbGlyph();
        private final SbGlyph.Data glyphData = new SbGlyph.Data();

        // 显示的数据
        private String time = "", speed = "0 B/s", temp = "";
        private int level = -1;
        private boolean charging, quick, powerSave, airplane;
        private int net = NET_NONE, wifiArcs = 3;
        private final List<Sim> sims = new ArrayList<>();
        // 所有已连接的 Wi-Fi 网络（双 WLAN 时为两个）：网络 → 信号格数；副 Wi-Fi 为默认网络以外的那个
        private final java.util.Map<Network, Integer> wifiNets = new java.util.HashMap<>();
        private Network defNet;
        private NetworkCapabilities defaultCaps;
        private final java.util.Map<Network, Integer> vpnNetworks = new java.util.HashMap<>();
        private int vpnTransport, vpnPaintedNet;
        private boolean vpnShown;

        private void syncVpnIcon() {
            boolean show = mergesVpn(this);
            if (show == vpnShown) return;
            vpnShown = show;
            KeyguardBar kg = keyguardBar;
            ViewGroup right = keyguard ? (kg == null ? null : kg.icons.get()) : wIcons.get();
            ViewGroup left = keyguard && kg != null ? kg.leftIcons.get() : null;
            if (right != null) right.post(right::requestLayout);
            if (left != null) left.post(left::requestLayout);
        }
        private int wifi2 = -1; // 副 Wi-Fi 信号格数，没有副 Wi-Fi 时为 -1

        // 本视图坐标：左侧文字区 Lw、右侧图标区 Rw。
        private float H, padL, ringPadL, ringPadR, Lw, Rw;
        private float readoutBaseline = Float.NaN;
        float visW;            // 实际宽度 = Rw + Lw
        private final boolean[] tierClock = new boolean[MAX_TIERS];
        private final boolean[] tierSpeed = new boolean[MAX_TIERS];
        private final boolean[] tierTemp = new boolean[MAX_TIERS];
        private final boolean[] tierCompact = new boolean[MAX_TIERS];
        private final float[] tierW = new float[MAX_TIERS];
        private int tierCount = 1;
        private int capSqueezeTier = TIER_FULL;
        private int tierH = -1;
        private float tierDensity = -1f;
        private boolean tierDirty = true;
        private int iosNarrowTier = -1, iosTightTier = -1;
        private IosLayout.Row normalRow, tightRow;
        private IosLayout rowOptions;
        private boolean iosSlot;
        private int nativeInsetPx = -1;
        private float iosLimit = Float.POSITIVE_INFINITY;
        private boolean clippingOverridden, oldChildren, oldPadding, oldParent;

        void syncClipping(boolean enable) {
            if (clippingOverridden == enable || !(getParent() instanceof ViewGroup row)
                    || !(row.getParent() instanceof ViewGroup parent)) return;
            if (enable) {
                oldChildren = row.getClipChildren();
                oldPadding = row.getClipToPadding();
                oldParent = parent.getClipChildren();
            }
            row.setClipChildren(!enable && oldChildren);
            row.setClipToPadding(!enable && oldPadding);
            parent.setClipChildren(!enable && oldParent);
            clippingOverridden = enable;
        }

        boolean limitIosWidth(float available) {
            // Only scale when even the last (signal + battery) tier is too wide.
            float limit = style == IosLayout.STYLE && tierCount > 0 && available < tierW[tierCount - 1]
                    ? (float) Math.floor(available) : Float.POSITIVE_INFINITY;
            if (limit == iosLimit) return false;
            iosLimit = limit;
            requestLayout();
            return true;
        }

        private final Runnable releaseSlot = () -> {
            if (iosSlot && !wantsSlot()) setSlot(false);
        };

        private boolean wantsSlot() {
            return on && style == IosLayout.STYLE && ios.hasNetwork(net, airplane, cellType());
        }

        private void setSlot(boolean value) {
            if (value == iosSlot) return;
            iosSlot = value;
            tierDirty = true;
            requestLayout();
        }

        private void networkChanged() {
            if (style == IosLayout.STYLE) {
                refreshRow();
                if (wantsSlot()) {
                    MAIN.removeCallbacks(releaseSlot);
                    setSlot(true);
                } else if (iosSlot && !MAIN.hasCallbacks(releaseSlot)) {
                    MAIN.postDelayed(releaseSlot, 300);
                }
            }
            invalidate();
        }

        /** 只取布局的目标坐标，避免跟随图标进出动画反复改变宽度。无可用图标时保留上次测量。 */
        private void updateNativeInset(ViewGroup icons) {
            if (icons.getWidth() <= 0 || fStateX == null || fStateVis == null) return;
            boolean rtl = icons.getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            float inset = Float.POSITIVE_INFINITY;
            for (int i = 0; i < icons.getChildCount(); i++) {
                View child = icons.getChildAt(i);
                if (child.getWidth() <= 0 || child.getVisibility() != VISIBLE) continue;
                Object state = viewStateOf(icons, child);
                if (readFloat(state, fStateVis, ICON_STATE_HIDDEN) == ICON_STATE_HIDDEN) continue;
                float x = readFloat(state, fStateX, Float.NaN);
                float end = rtl ? x : icons.getWidth() - x - child.getWidth();
                if (end >= 0) inset = Math.min(inset, end);
            }
            if (inset > px(this, 6)) return;
            int measured = Math.round(inset);
            if (measured == nativeInsetPx) return;
            int previous = nativeInsetPx < 0 ? px(this, 3) : nativeInsetPx;
            nativeInsetPx = measured;
            if (previous != measured) {
                tierDirty = true;
                post(this::requestLayout);
            }
        }

        private float glyphStartPadding(float height, boolean empty, boolean compact) {
            if (!empty || compact) return 0;
            if (style != IosLayout.STYLE) return height * .1f;
            float density = getResources().getDisplayMetrics().density;
            return normalRow.leadingPadding(iosSlot, net == NET_WIFI, density, height,
                    nativeInsetPx < 0 ? px(this, 3) : nativeInsetPx, px(this, iconGapDp), px(this, GAP_DEFAULT));
        }

        private void refreshRow() {
            if (style != IosLayout.STYLE) return;
            boolean roam = false;
            if (!airplane && ios.roaming) {
                for (Sim sim : sims) roam |= sim.inService && sim.roaming;
            }
            if (rowOptions == ios && normalRow.showR == roam
                    && normalRow.digitsWidth == ios.rightDigitsWidth(level)
                    && normalRow.outsideBolt == (charging && !ios.inlineBolt)) return;
            rowOptions = ios;
            normalRow = ios.new Row(roam, charging, false, level);
            tightRow = ios.new Row(roam, charging, true, level);
            tierDirty = true;
            requestLayout();
        }

        /** 第一个可见内容（文字，没有文字时为圆环）左端 x（本视图坐标）。 */
        float contentLeft() {
            return Lw > 0 ? padL : ringPadL;
        }

        boolean isSingleLineSmallReadout() {
            if (keyguard || tierCount <= 0) return false;
            int t = Math.max(0, Math.min(capSqueezeTier, tierCount - 1));
            return !tierClock[t] && (tierSpeed[t] != tierTemp[t]);
        }

        void setSqueezeTier(int tier, boolean relayout) {
            int clamped = Math.max(0, Math.min(tier, Math.max(0, tierCount - 1)));
            if (capSqueezeTier == clamped) return;
            capSqueezeTier = clamped;
            if (relayout) {
                requestLayout();
                invalidate();
            }
        }

        void ensureTierWidths(int h) {
            if (keyguard || h <= 0) return;
            float d = getResources().getDisplayMetrics().density;
            if (!tierDirty && tierH == h && Float.compare(tierDensity, d) == 0) return;
            tierH = h;
            tierDensity = d;
            tierDirty = false;
            iosNarrowTier = iosTightTier = -1;
            if (style != IosLayout.STYLE)
                glyph.configure(h, px(this, ringDp), ringWK, dotK, style, layout, showDualWifi, drain, wifiStyle);
            float glyphW = style == IosLayout.STYLE
                    ? normalRow.width(iosSlot) * normalRow.pixelScale(iosSlot, d, h) : glyph.width();
            float rPadR = h * 0.12f;
            boolean customSpeed = useCustomSpeed();
            boolean nativeSpeed = useNativeSpeed();
            tierCount = 0;
            // 档 0：用户完整配置（原字号与标准边距；原生网速模式下 Cap 不画自定义网速）
            addTier(hideClock, customSpeed, showTemp, false, h, glyphW, rPadR, true);
            if (nativeSpeed) {
                if (hideClock) {
                    if (showTemp) addTier(true, false, false, true, h, glyphW, rPadR, false);
                } else if (showTemp) {
                    addTier(false, false, true, true, h, glyphW, rPadR, false);
                }
            } else if (hideClock) {
                if (customSpeed && showTemp) addTier(true, true, false, true, h, glyphW, rPadR, false);
                addTier(true, false, false, true, h, glyphW, rPadR, false);
                if (customSpeed && showTemp) addTier(false, true, true, true, h, glyphW, rPadR, false);
                else if (customSpeed) addTier(false, true, false, true, h, glyphW, rPadR, false);
                if (showTemp) addTier(false, false, true, true, h, glyphW, rPadR, false);
            } else {
                if (customSpeed && showTemp) addTier(false, true, true, true, h, glyphW, rPadR, false);
                else if (customSpeed) addTier(false, true, false, true, h, glyphW, rPadR, false);
                if (showTemp) addTier(false, false, true, true, h, glyphW, rPadR, false);
            }
            // 去掉读数，必要时再收起 iOS 网络槽。
            addTier(false, false, false, true, h, glyphW, rPadR, false);
            if (style == IosLayout.STYLE) {
                // Reclaim the inset and tighten gaps before dropping the network slot.
                float tightW = tightRow.width(iosSlot) * tightRow.pixelScale(iosSlot, d, h);
                if (tightW + rPadR < tierW[tierCount - 1] - .5f) {
                    iosTightTier = tierCount;
                    addTier(false, false, false, true, h, tightW, rPadR, true);
                }
                if (iosSlot) {
                    iosNarrowTier = tierCount;
                    float minW = tightRow.width(false) * tightRow.pixelScale(false, d, h);
                    addTier(false, false, false, true, h, minW, rPadR, true);
                }
            }
            if (capSqueezeTier >= tierCount) {
                capSqueezeTier = tierCount - 1;
                squeezeTier = capSqueezeTier;
            }
            applyReadoutsForTier(h, capSqueezeTier);
        }

        float tierWidth(int tier) {
            if (tierCount <= 0) return 0f;
            int t = Math.max(0, Math.min(tier, tierCount - 1));
            return tierW[t];
        }

        private void addTier(boolean c, boolean s, boolean tp, boolean compact,
                             int h, float glyphW, float rPadR, boolean force) {
            if (tierCount >= MAX_TIERS) return;
            if (!force && tierCount > 0) {
                int prev = tierCount - 1;
                if (tierClock[prev] == c && tierSpeed[prev] == s && tierTemp[prev] == tp
                        && tierCompact[prev] == compact) {
                    return;
                }
            }
            readouts.configure(h, textK, c, s, tp, compact);
            boolean empty = readouts.width() <= 0f;
            float pL = empty ? 0f : (compact ? h * 0.03f : h * 0.1f);
            float gapR = compact ? h * 0.03f : h * 0.06f;
            float rPadL = glyphStartPadding(h, empty, tierCount > TIER_FULL);
            float lw = empty ? 0f : pL + readouts.width() + gapR;
            float rw = rPadL + glyphW + rPadR;
            float w = lw + rw;
            if (!force && tierCount > 0 && w >= tierW[tierCount - 1] - 0.5f) {
                return; // 未能有效缩窄，跳过无效中间档位
            }
            int idx = tierCount++;
            tierClock[idx] = c;
            tierSpeed[idx] = s;
            tierTemp[idx] = tp;
            tierCompact[idx] = compact;
            tierW[idx] = w;
        }

        private void applyReadoutsForTier(int h, int tier) {
            if (tierCount <= 0) {
                readouts.configure(h, textK, hideClock, useCustomSpeed(), showTemp, false);
                return;
            }
            int t = Math.max(0, Math.min(tier, tierCount - 1));
            readouts.configure(h, textK, tierClock[t], tierSpeed[t], tierTemp[t], tierCompact[t]);
        }

        /** 返回能完整装入 availW 的最丰富档位索引，空间极窄时返回末档。 */
        int pickTier(float availW) {
            if (keyguard || tierCount <= 1) return TIER_FULL;
            for (int t = TIER_FULL; t < tierCount - 1; t++) {
                if (tierW[t] <= availW + 0.5f) return t;
            }
            return tierCount - 1;
        }

        // 网速采样
        private long lastBytes = -1, lastT;
        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!on || !useCustomSpeed()) {
                    lastBytes = -1;
                    return;
                }
                sampleSpeed();
                if (isAttachedToWindow()) postDelayed(this, 1000);
            }
        };

        private final BroadcastReceiver rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (!listening) return;
                String a = i.getAction();
                if (a == null) return;
                switch (a) {
                    case Intent.ACTION_BATTERY_CHANGED:
                        onBattery(i);
                        break;
                    case Intent.ACTION_TIME_TICK:
                    case Intent.ACTION_TIME_CHANGED:
                    case Intent.ACTION_TIMEZONE_CHANGED:
                        updateTime();
                        break;
                    case WifiManager.RSSI_CHANGED_ACTION:
                        onRssi(i.getIntExtra(WifiManager.EXTRA_NEW_RSSI, Integer.MIN_VALUE));
                        break;
                    case PowerManager.ACTION_POWER_SAVE_MODE_CHANGED:
                        PowerManager pm = c.getSystemService(PowerManager.class);
                        powerSave = pm != null && pm.isPowerSaveMode();
                        invalidate();
                        break;
                    case Intent.ACTION_AIRPLANE_MODE_CHANGED:
                        readAirplane();
                        break;
                    case android.media.AudioManager.RINGER_MODE_CHANGED_ACTION:
                    case android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED:
                    case android.app.AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED:
                        if (!keyguard && wCap.get() == Cap.this) {
                            try {
                                iosClock.refreshStatus();
                            } catch (RuntimeException error) {
                                Log.w(TAG, "Clock status unavailable", error);
                            }
                        }
                        break;
                    default:
                        break;
                }
            }
        };

        private SbDataSim dataSim;
        private final Runnable dataChanged = this::onDataChanged;

        private void onDataChanged() {
            if (!listening || dataSim == null) return;
            defNet = dataSim.network();
            defaultCaps = dataSim.capabilities();
            updateNetwork();
            updateWifi2();
        }

        // The user VPN is not necessarily reported as SystemUI's default network.
        private final ConnectivityManager.NetworkCallback vpnCb = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onCapabilitiesChanged(Network n, NetworkCapabilities nc) {
                if (!listening) return;
                if (isVpn(nc)) {
                    int route = physicalMask(nc);
                    vpnNetworks.put(n, route == 0 ? SbGlyph.VPN_UNKNOWN_ROUTE : route);
                    updateNetwork();
                } else if (vpnNetworks.remove(n) != null) {
                    updateNetwork();
                }
            }

            @Override
            public void onLost(Network n) {
                if (vpnNetworks.remove(n) != null) updateNetwork();
            }
        };

        private static boolean isVpn(NetworkCapabilities nc) {
            return nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
        }

        private static int physicalMask(NetworkCapabilities nc) {
            if (nc == null) return 0;
            return (isWifi(nc) ? NET_WIFI : 0)
                    | (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? NET_CELL : 0);
        }

        /** 监听所有 Wi-Fi 网络（含双 WLAN 的第二个），用来画副 Wi-Fi。 */
        private final ConnectivityManager.NetworkCallback wifiCb = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onCapabilitiesChanged(Network n, NetworkCapabilities nc) {
                if (!listening) return;
                if (!isWifi(nc)) {
                    if (wifiNets.remove(n) != null) updateWifi2();
                    return;
                }
                Integer old = wifiNets.get(n);
                int a = old == null ? 3 : old;
                if (nc.getTransportInfo() instanceof WifiInfo) {
                    int rssi = ((WifiInfo) nc.getTransportInfo()).getRssi();
                    if (rssi != Integer.MIN_VALUE && rssi > -127) a = arcsFor(rssi);
                }
                wifiNets.put(n, a);
                updateWifi2();
            }

            @Override
            public void onLost(Network n) {
                wifiNets.remove(n);
                updateWifi2();
            }
        };

        /** 是否为 Wi-Fi 网络：标准 TRANSPORT_WIFI，或 vivo 双 WLAN 的 EXTWIFI（传输类型私有，但 TransportInfo 同样是 WifiInfo）。 */
        private static boolean isWifi(NetworkCapabilities nc) {
            if (nc == null) return false;
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return true;
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false;
            return nc.getTransportInfo() instanceof WifiInfo;
        }

        private void updateWifi2() {
            int w = -1;
            if (wifiNets.size() >= 2) {
                for (java.util.Map.Entry<Network, Integer> en : wifiNets.entrySet()) {
                    if (!en.getKey().equals(defNet)) {
                        w = en.getValue();
                        break;
                    }
                }
            }
            if (w != wifi2) {
                wifi2 = w;
                if (showDualWifi) invalidate();
            }
        }

        private final SubscriptionManager.OnSubscriptionsChangedListener subL =
                new SubscriptionManager.OnSubscriptionsChangedListener() {
                    @Override
                    public void onSubscriptionsChanged() {
                        rebuildSims();
                    }
                };

        /** 卡槽信号和漫游按各自订阅读取，制式只由当前数据卡的回调提供。 */
        private final class Sim extends TelephonyCallback implements TelephonyCallback.SignalStrengthsListener,
                TelephonyCallback.ServiceStateListener {
            final int subId;
            final TelephonyManager tm;
            int lv;
            boolean inService = true, roaming;

            Sim(int subId, TelephonyManager tm) {
                this.subId = subId;
                this.tm = tm;
            }

            @Override
            public void onSignalStrengthsChanged(SignalStrength s) {
                if (!listening || !sims.contains(this)) return;
                lv = SbDataSim.level(s.getLevel());
                invalidate();
            }

            @Override
            public void onServiceStateChanged(ServiceState ss) {
                if (!listening || !sims.contains(this)) return;
                inService = ss.getState() == ServiceState.STATE_IN_SERVICE;
                roaming = ss.getRoaming();
                networkChanged();
            }

        }

        Cap(Context c, boolean keyguard) {
            super(c);
            this.keyguard = keyguard;
            setWillNotDraw(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            setClickable(false);
            setFocusable(false);
        }

        // ---------- 生命周期与数据源 ----------

        private boolean listening;

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (on) startListening();
        }

        private void startListening() {
            if (listening) return;
            listening = true;
            refreshRow();
            Context c = getContext();
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_BATTERY_CHANGED);
            if (!keyguard) {
                f.addAction(Intent.ACTION_TIME_TICK);
                f.addAction(Intent.ACTION_TIME_CHANGED);
                f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
                f.addAction(android.media.AudioManager.RINGER_MODE_CHANGED_ACTION);
                f.addAction(android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED);
                f.addAction(android.app.AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED);
            }
            f.addAction(WifiManager.RSSI_CHANGED_ACTION);
            f.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
            f.addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED);
            readAirplane();
            try {
                Intent sticky = Build.VERSION.SDK_INT >= 33
                        ? c.registerReceiver(rx, f, null, MAIN, Context.RECEIVER_EXPORTED)
                        : c.registerReceiver(rx, f, null, MAIN);
                if (sticky != null && Intent.ACTION_BATTERY_CHANGED.equals(sticky.getAction())) {
                    onBattery(sticky);
                } else {
                    Intent bat = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                    if (bat != null) onBattery(bat);
                }
            } catch (Throwable t) {
                Log.w(TAG, "sb capsule receiver failed", t);
            }
            try {
                PowerManager pm = c.getSystemService(PowerManager.class);
                powerSave = pm != null && pm.isPowerSaveMode();
            } catch (Throwable ignored) {
            }
            dataSim = SbDataSim.attach(c, dataChanged);
            onDataChanged();
            try {
                ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
                if (cm != null) cm.registerNetworkCallback(new android.net.NetworkRequest.Builder()
                        .clearCapabilities().addTransportType(NetworkCapabilities.TRANSPORT_VPN).build(), vpnCb, MAIN);
            } catch (Throwable t) {
                Log.w(TAG, "sb capsule: dedicated VPN listener unavailable", t);
            }
            registerWifi(c);
            try {
                c.getSystemService(SubscriptionManager.class).addOnSubscriptionsChangedListener(c.getMainExecutor(), subL);
            } catch (Throwable t) {
                Log.w(TAG, "sb capsule subscription listener failed", t);
            }
            rebuildSims();
            if (!keyguard) {
                updateTime();
                lastBytes = -1;
                removeCallbacks(tick);
                if (on && useCustomSpeed()) post(tick);
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            stopListening();
            super.onDetachedFromWindow();
        }

        private void stopListening() {
            if (!listening) return;
            listening = false;
            removeCallbacks(tick);
            MAIN.removeCallbacks(releaseSlot);
            iosSlot = false;
            tierDirty = true;
            Context c = getContext();
            try {
                c.unregisterReceiver(rx);
            } catch (Throwable ignored) {
            }
            if (dataSim != null) dataSim.detach(dataChanged);
            dataSim = null;
            try {
                c.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(wifiCb);
            } catch (Throwable ignored) {
            }
            try {
                c.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(vpnCb);
            } catch (Throwable ignored) {
            }
            defNet = null;
            defaultCaps = null;
            vpnNetworks.clear();
            vpnTransport = vpnPaintedNet = net = NET_NONE;
            syncVpnIcon();
            wifiNets.clear();
            wifi2 = -1;
            try {
                c.getSystemService(SubscriptionManager.class).removeOnSubscriptionsChangedListener(subL);
            } catch (Throwable ignored) {
            }
            for (Sim s : sims) unregister(s);
            sims.clear();
        }

        @Override
        protected void onConfigurationChanged(Configuration cfg) {
            super.onConfigurationChanged(cfg);
            nativeInsetPx = -1;
            tierDirty = true;
            if (!keyguard && on && style == IosLayout.STYLE && !hideClock)
                updateIosClock(wClock.get());
            if (!keyguard) cancelRecover();
            updateTime();
            requestLayout();
        }

        /**
         * vivo 双 WLAN 的第二个网络（wlan1）传输类型是厂商私有的 EXTWIFI 而不是 TRANSPORT_WIFI，
         * 按 Wi-Fi 传输监听收不到它。这里不限传输类型监听全部网络，再用 {@link #isWifi} 过滤；失败则退回按 Wi-Fi 监听。
         */
        private void registerWifi(Context c) {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            if (cm == null) return;
            try {
                android.net.NetworkRequest req = new android.net.NetworkRequest.Builder().clearCapabilities().build();
                cm.registerNetworkCallback(req, wifiCb, MAIN);
                return;
            } catch (Throwable t) {
                Log.w(TAG, "sb capsule wifi listen (all) failed, fallback", t);
            }
            try {
                cm.registerNetworkCallback(new android.net.NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiCb, MAIN);
            } catch (Throwable t) {
                Log.w(TAG, "sb capsule wifi listen failed", t);
            }
        }

        private void readAirplane() {
            boolean a;
            try {
                a = android.provider.Settings.Global.getInt(getContext().getContentResolver(),
                        android.provider.Settings.Global.AIRPLANE_MODE_ON, 0) != 0;
            } catch (Throwable t) {
                a = false;
            }
            if (a != airplane) {
                airplane = a;
                networkChanged();
            }
        }

        void reload() {
            tierDirty = true;
            if (!on) {
                stopListening();
                return;
            }
            refreshRow();
            if (isAttachedToWindow()) startListening();
            MAIN.removeCallbacks(releaseSlot);
            setSlot(wantsSlot());
            vpnPaintedNet = NET_NONE;
            if (isAttachedToWindow()) updateNetwork();
            lastBytes = -1;
            if (!keyguard) {
                removeCallbacks(tick);
                if (on && useCustomSpeed() && isAttachedToWindow()) post(tick);
            }
            updateTime();
            requestLayout();
            invalidate();
        }

        private void onBattery(Intent i) {
            int lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int st = i.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
            boolean plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            int t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
            int engine = i.getIntExtra("engine", 0); // vivo：1 / 3 为快充（与锁屏 BatteryStatus.isQuickCharging 一致）
            level = lv < 0 || sc <= 0 ? -1 : Math.round(lv * 100f / sc);
            charging = plugged && (st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL);
            quick = charging && (engine == 1 || engine == 3);
            refreshRow();
            temp = t == Integer.MIN_VALUE ? "" : String.format(Locale.US, "%.1f°C", t / 10f);
            invalidate();
        }

        private void updateTime() {
            String s = android.text.format.DateFormat.format(
                    android.text.format.DateFormat.is24HourFormat(getContext()) ? "HH:mm" : "h:mm",
                    System.currentTimeMillis()).toString();
            if (!s.equals(time)) {
                time = s;
                invalidate();
            }
        }

        private void updateNetwork() {
            NetworkCapabilities nc = defaultCaps;
            int physical = physicalMask(nc);
            boolean defaultVpn = isVpn(nc);
            int observed = 0;
            if (defaultVpn) {
                Integer received = vpnNetworks.get(defNet);
                observed = physical != 0 ? physical : received == null ? SbGlyph.VPN_UNKNOWN_ROUTE : received;
            } else {
                for (int route : vpnNetworks.values()) observed |= route;
            }
            int target = SbGlyph.resolveVpnTransport(observed, defaultVpn ? NET_NONE : physical);
            int n = (physical & NET_WIFI) != 0 ? NET_WIFI : (physical & NET_CELL) != 0 ? NET_CELL : NET_NONE;
            if (mergeVpn && target != NET_NONE) n = target;
            if (n == NET_NONE && nc != null && !defaultVpn && nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                n = NET_WIFI;
                wifiArcs = 3;
            }
            if (n == NET_WIFI && nc != null && nc.getTransportInfo() instanceof WifiInfo info) {
                int rssi = info.getRssi();
                if (rssi != Integer.MIN_VALUE && rssi > -127) wifiArcs = arcsFor(rssi);
            }
            if (style == IosLayout.STYLE && (net == NET_WIFI) != (n == NET_WIFI)) {
                tierDirty = true;
                requestLayout();
            }
            net = n;
            if (vpnTransport != target || vpnPaintedNet != net) vpnPaintedNet = NET_NONE;
            vpnTransport = target;
            syncVpnIcon();
            networkChanged();
        }

        private void onRssi(int rssi) {
            if (rssi == Integer.MIN_VALUE || rssi <= -127) return;
            int a = arcsFor(rssi);
            if (a != wifiArcs) {
                wifiArcs = a;
                if (net == NET_WIFI) invalidate();
            }
        }

        private int arcsFor(int rssi) {
            try {
                WifiManager wm = getContext().getSystemService(WifiManager.class);
                int max = wm.getMaxSignalLevel();
                int lv = wm.calculateSignalLevel(rssi);
                return max <= 0 ? 3 : Math.max(1, Math.min(3, Math.round(lv * 3f / max)));
            } catch (Throwable t) {
                return rssi >= -60 ? 3 : rssi >= -75 ? 2 : 1;
            }
        }

        private void rebuildSims() {
            if (!listening) return;
            if (!isAttachedToWindow()) return;
            List<Integer> ids = new ArrayList<>();
            try {
                SubscriptionManager sm = getContext().getSystemService(SubscriptionManager.class);
                List<SubscriptionInfo> l = sm == null ? null : sm.getActiveSubscriptionInfoList();
                if (l != null) {
                    List<SubscriptionInfo> s = new ArrayList<>(l);
                    s.sort((a, b) -> SbDataSim.compareSlots(a.getSimSlotIndex(), a.getSubscriptionId(),
                            b.getSimSlotIndex(), b.getSubscriptionId()));
                    for (SubscriptionInfo si : s) {
                        int id = si.getSubscriptionId();
                        if (SbDataSim.valid(id) && !ids.contains(id)) ids.add(id);
                        if (ids.size() == 2) break;
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "sb capsule subscriptions failed", t);
            }
            boolean same = ids.size() == sims.size();
            for (int i = 0; same && i < ids.size(); i++) same = ids.get(i) == sims.get(i).subId;
            if (dataSim != null) dataSim.readRoute();
            if (same) {
                networkChanged();
                return;
            }
            for (Sim s : sims) unregister(s);
            sims.clear();
            TelephonyManager base = getContext().getSystemService(TelephonyManager.class);
            if (base != null) {
                for (int id : ids) {
                    try {
                        TelephonyManager tm = base.createForSubscriptionId(id);
                        Sim s = new Sim(id, tm);
                        tm.registerTelephonyCallback(getContext().getMainExecutor(), s);
                        sims.add(s);
                    } catch (Throwable t) {
                        Log.w(TAG, "sb capsule telephony callback failed for sub " + id, t);
                    }
                }
            }
            Log.i(TAG, "sb capsule active SIMs=" + sims.size());
            networkChanged();
        }

        private void unregister(Sim s) {
            try {
                s.tm.unregisterTelephonyCallback(s);
            } catch (Throwable ignored) {
            }
        }

        private void sampleSpeed() {
            if (!on || !useCustomSpeed()) return;
            Display d = getDisplay();
            if (d == null || d.getState() != Display.STATE_ON || !isShown()) {
                lastBytes = -1;
                return;
            }
            long rx = TrafficStats.getTotalRxBytes(), tx = TrafficStats.getTotalTxBytes();
            if (rx == TrafficStats.UNSUPPORTED || tx == TrafficStats.UNSUPPORTED) {
                lastBytes = -1;
                return;
            }
            long b = rx + tx;
            long t = SystemClock.elapsedRealtime();
            if (lastBytes >= 0 && b >= lastBytes && t > lastT) {
                String s = fmtSpeed((b - lastBytes) * 1000.0 / (t - lastT));
                if (!s.equals(speed)) {
                    speed = s;
                    invalidate();
                }
            }
            lastBytes = b;
            lastT = t;
        }

        // ---------- 几何 ----------

        void setReadoutBaseline(float baseline) {
            if (Float.compare(readoutBaseline, baseline) == 0) return;
            readoutBaseline = baseline;
            invalidate();
        }

        private void geom(int h, int tier, float maxWidth) {
            H = h;
            boolean compact = false;
            if (!keyguard) {
                ensureTierWidths(h);
                int t = Math.max(0, Math.min(tier, Math.max(0, tierCount - 1)));
                compact = tierCount > 0 && tierCompact[t];
                applyReadoutsForTier(h, t);
            } else if (style != IosLayout.STYLE) {
                glyph.configure(H, px(this, ringDp), ringWK, dotK, style, layout, showDualWifi, drain, wifiStyle);
            }
            boolean empty = keyguard || readouts.width() <= 0f;
            padL = empty ? 0f : (compact ? H * 0.03f : H * 0.1f);
            float gapR = compact ? H * 0.03f : H * 0.06f;
            ringPadL = glyphStartPadding(H, empty, !keyguard && tier > TIER_FULL);
            ringPadR = H * 0.12f;
            Lw = empty ? 0f : padL + readouts.width() + gapR;
            if (style == IosLayout.STYLE) {
                float density = getResources().getDisplayMetrics().density;
                float room = Math.min(maxWidth, iosLimit);
                if (room < ringPadL + ringPadR + tightRow.width(false) * density) ringPadL = ringPadR = 0;
                room -= Lw + ringPadL + ringPadR;
                boolean tight = (!keyguard && (tier == iosTightTier || tier == iosNarrowTier))
                        || normalRow.width(iosSlot) * normalRow.pixelScale(iosSlot, density, h) > room + .5f;
                IosLayout.Row row = tight ? tightRow : normalRow;
                boolean network = iosSlot && (keyguard || tier != iosNarrowTier)
                        && row.width(true) * row.pixelScale(true, density, h) <= room + .5f;
                glyph.configureIos(ios, row, h, density, network, room);
            }
            Rw = ringPadL + glyph.width() + ringPadR;
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int h = MeasureSpec.getMode(hSpec) == MeasureSpec.UNSPECIFIED ? px(this, CONTENT_DP) : MeasureSpec.getSize(hSpec);
            if (keyguard) h = Math.min(h, px(this, CONTENT_DP));
            if (!on) {
                setMeasuredDimension(0, h);
                return;
            }
            int tier = keyguard ? TIER_FULL : capSqueezeTier;
            if (!keyguard && MeasureSpec.getMode(wSpec) != MeasureSpec.UNSPECIFIED) {
                int maxW = MeasureSpec.getSize(wSpec);
                ensureTierWidths(h);
                int fitTier = pickTier(maxW);
                if (fitTier > tier) {
                    tier = fitTier;
                    capSqueezeTier = tier;
                    squeezeTier = tier;
                }
            }
            try {
                geom(h, tier, MeasureSpec.getMode(wSpec) == MeasureSpec.UNSPECIFIED
                        ? Float.POSITIVE_INFINITY : MeasureSpec.getSize(wSpec));
            } catch (RuntimeException error) {
                if (style != IosLayout.STYLE) throw error;
                disableIos(error);
                setMeasuredDimension(0, h);
                return;
            }
            // iOS 样式在 geom 中根据系统测量约束及原子岛边界限制最终宽度。
            visW = Rw + Lw;
            if (DEBUG) Log.i(TAG, "sb capsule measure tier=" + tier + " Lw=" + Lw + " Rw=" + Rw);
            setMeasuredDimension((int) Math.ceil(visW), h);
        }

        // ---------- 绘制 ----------

        @Override
        protected void onDraw(Canvas c) {
            if (!on || H <= 0) return;
            if (style != IosLayout.STYLE) {
                drawContent(c);
                return;
            }
            int save = c.save();
            try {
                drawContent(c);
            } catch (RuntimeException error) {
                disableIos(error);
            } finally {
                c.restoreToCount(save);
            }
        }

        private void drawContent(Canvas c) {
            if (Lw > 0) readouts.draw(c, padL + readouts.width(), H / 2f, time, speed, temp, fg, readoutBaseline);
            glyphData.level = level;
            glyphData.charging = charging;
            glyphData.quick = quick;
            glyphData.powerSave = powerSave;
            glyphData.airplane = airplane;
            glyphData.vpn = canTintVpn(this);
            glyphData.net = net;
            glyphData.wifiArcs = wifiArcs;
            glyphData.wifi2 = wifi2;
            glyphData.cellType = airplane ? "" : cellType();
            glyphData.simCount = airplane ? 0 : Math.min(sims.size(), glyphData.signal.length);
            glyphData.roaming = false;
            for (int i = 0; i < glyphData.simCount; i++) {
                Sim sim = sims.get(i);
                glyphData.roaming |= sim.inService && sim.roaming;
                glyphData.signal[i] = sim.inService ? sim.lv : 0;
            }
            boolean painted = glyph.draw(c, visW - ringPadR - glyph.width() / 2f, H / 2f,
                    glyphData, keyguard ? keyguardColor : fg, colorful);
            vpnPaintedNet = painted ? net : NET_NONE;
            syncVpnIcon();
        }

        /** 当前数据卡的网络制式（4G / 5G 等），没有时为空串。 */
        private String cellType() {
            if (dataSim == null || !SbDataSim.valid(dataSim.id())) return "";
            for (Sim sim : sims) {
                if (sim.subId == dataSim.id()) return sim.inService ? dataSim.label() : "";
            }
            return "";
        }
    }

    // ---------------- 工具 ----------------

    private static String fmtSpeed(double bps) {
        if (bps < 1000) return Math.round(bps) + " B/s";
        double v = bps / 1024;
        String unit = "KB/s";
        if (v >= 1000) {
            v /= 1024;
            unit = "MB/s";
        }
        if (v >= 1000) {
            v /= 1024;
            unit = "GB/s";
        }
        String f = v < 10 ? "%.2f" : v < 100 ? "%.1f" : "%.0f";
        return String.format(Locale.US, f, v) + " " + unit;
    }

    /** 状态栏网络制式：5G-A（NR_ADVANCED）、5G（NR / NSA）、4G、3G、2G。 */
    static String typeName(TelephonyDisplayInfo d) {
        switch (d.getOverrideNetworkType()) {
            case TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED:
                return "5GA";
            case TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA:
            case 4: // OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE（已弃用）
                return "5G";
            default:
                break;
        }
        return networkName(d.getNetworkType());
    }

    static String networkName(int networkType) {
        switch (networkType) {
            case TelephonyManager.NETWORK_TYPE_NR:
                return "5G";
            case TelephonyManager.NETWORK_TYPE_LTE:
                return "4G";
            case TelephonyManager.NETWORK_TYPE_UMTS:
            case TelephonyManager.NETWORK_TYPE_HSDPA:
            case TelephonyManager.NETWORK_TYPE_HSUPA:
            case TelephonyManager.NETWORK_TYPE_HSPA:
            case TelephonyManager.NETWORK_TYPE_HSPAP:
            case TelephonyManager.NETWORK_TYPE_TD_SCDMA:
            case TelephonyManager.NETWORK_TYPE_EVDO_0:
            case TelephonyManager.NETWORK_TYPE_EVDO_A:
            case TelephonyManager.NETWORK_TYPE_EVDO_B:
            case TelephonyManager.NETWORK_TYPE_EHRPD:
                return "3G";
            case TelephonyManager.NETWORK_TYPE_GPRS:
            case TelephonyManager.NETWORK_TYPE_EDGE:
            case TelephonyManager.NETWORK_TYPE_CDMA:
            case TelephonyManager.NETWORK_TYPE_1xRTT:
            case TelephonyManager.NETWORK_TYPE_GSM:
                return "2G";
            default:
                return "";
        }
    }

    private static Method optMethod(String name, Class<?>... types) {
        try {
            return View.class.getMethod(name, types);
        } catch (Throwable t) {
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
}
