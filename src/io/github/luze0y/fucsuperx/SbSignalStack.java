package io.github.luze0y.fucsuperx;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.BlendMode;
import android.graphics.BlendModeColorFilter;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.telephony.SubscriptionManager;
import android.util.Log;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * 原生状态栏双卡信号上下堆叠（SystemUI 主进程）。
 *
 * 仅作用于顶栏与锁屏的 StatusIconContainer（mIsTopStatusBar || mIsKeyguardStatusBar），
 * 绝不触碰控制中心 qs_mobile_carrier_group；当 mIgnoredSlots 包含 "mobile"（如状态栏胶囊接管顶栏
 * 或锁屏同步开启）时自动跳过并完整还原，与 SbCapsule 零冲突。
 *
 * 管线与排版规范：
 * - 按 SubscriptionManager.getSlotIndex(subId)（兜底 subId）区分卡 1（宿主 primary）与卡 2（secondary）；
 * - 卡 2 保持 attached（持续接收 MobileIconBinder 信号/制式/漫游更新），通过 Hook
 *   ModernStatusBarView.isIconVisible() 返回 false，由原生 StatusIconContainer 自动收紧宽度与驱动原子岛避让；
 * - Hook VivoMobileSignal.setLevel(int, boolean, boolean) 记录两张卡实时等级并刷新宿主 StackedSignalDrawable；
 * - 网络制式标（5G/5GA/4G 等）只读取实际数据卡，且仅在使用移动数据网络（非 Wi-Fi 且移动数据开启）时显示：
 *   置于堆叠信号格正右侧（顺序：[漫游R(如有)] [堆叠信号格] [约 2.0dp 间距 + 0.5dp 格右余白] [iOS 风格自绘 5G/4G]），
 *   由 NetworkTypeDrawable 以无衬线轻中等字重（520）+ Paint.getTextBounds 实测墨迹高度精确缩放到 11.0dp，
 *   并在 12.0dp 同高框内以 baselineY = 11.8dp - bounds.bottom 绘制，与信号第 4 格顶部（0.8dp）和卡 2 底部（11.8dp）双边齐平；
 *   无法映射的罕见图标安全回退原 Drawable；连 Wi-Fi 或关闭移动数据时一律隐藏 #mobile_type，宽度紧凑收回到 14.8dp；
 * - 堆叠生效期间彻底隐藏宿主与副卡的 #inout_container / #mobile_in / #mobile_out 上下数据箭头，并拦截 View.setVisibility
 *   防止流量活跃时重新露出或占据信号左侧空白；
 * - 单卡 / 无卡 / 飞行模式 / SbCapsule 接管 / 关闭开关时完整还原所有被改过的 width/height/scaleType/margin/gravity/Drawable/Visibility 与原生信号等级。
 */
final class SbSignalStack {
    static final String PROP_ON = "persist.land.sb_signal_stack";
    static final String PROP_HIDE_TYPE = "persist.land.sb_signal_stack_hide_type";
    static final String PROP_TYPE_SCALE = "persist.land.sb_signal_stack_type_scale";
    static final String PROP_TYPE_FONT = "persist.land.sb_signal_stack_type_font";

    private static final String TAG = "FucSuperX";
    private static final String SYSUI = "com.android.systemui";
    private static final String SYSUI_PLUGIN = "com.vivo.systemuiplugin";
    private static final String SIC = "com.android.systemui.statusbar.phone.StatusIconContainer";
    private static final String ICON_DISPLAYABLE = "com.android.systemui.statusbar.StatusIconDisplayable";
    private static final String ICON_VIEW = "com.android.systemui.statusbar.StatusBarIconView";
    private static final String MODERN_VIEW = "com.android.systemui.statusbar.pipeline.shared.ui.view.ModernStatusBarView";
    private static final String MOBILE_VIEW = "com.android.systemui.statusbar.pipeline.mobile.ui.view.ModernStatusBarMobileView";
    private static final String VIVO_SIGNAL = "com.vivo.systemui.statusbar.network.VivoMobileSignal";
    private static final String ANIM_IV = "com.android.systemui.statusbar.AnimatedImageView";
    private static final String SLOT_MOBILE = "mobile";
    // OriginOS 17.0.10 的精简模式按功能拆槽，不再给每张实体卡分配一个 mobile。
    static final String STACKED = "vivo_stacked_mobile";
    static final String SIMPLE_TYPE = "vivo_simple_network_type";
    static final String VIRTUAL_ONE = "vivo_simple_virtual_mobile_one";
    static final String VIRTUAL_OTHER = "vivo_simple_virtual_mobile_other";
    private static final String SLOT_WIFI = "wifi";
    private static final String FONT_SYS = "sys";
    private static final String FONT_LOCK = "lock";
    private static final int TYPE_SCALE_MIN = 80;
    private static final int TYPE_SCALE_MAX = 120;
    private static final int TYPE_SCALE_DEFAULT = 100;
    private static final int STATE_ICON = 0;
    private static final int ISLAND_ANIM_DISAPPEAR = 2; // ViewState.ICON_DISAPPEAR_FOR_ISLAND_APPEAR

    /** 未知/非制式资源 ID 的负缓存哨兵值（避免重复查资源表）。 */
    private static final String LABEL_UNKNOWN = "";
    /** 信号框右侧到制式图标的布局间距（dp）：叠加信号框内 0.5dp 右余白，视觉间距约 2.5~2.7dp。 */
    private static final float TYPE_GAP_DP = 2.0f;
    /** 原子岛挤压自动隐藏网络制式后，空间恢复的宽度回滞（dp），避免边缘反复闪烁。 */
    private static final float SQUEEZE_RECOVER_HYST_DP = 4.0f;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Thread MAIN_THREAD = Looper.getMainLooper().getThread();

    private final XposedModule module;
    private volatile boolean enabled;
    private volatile boolean hideType;
    private volatile int typeScale = TYPE_SCALE_DEFAULT;
    private volatile String typeFont = FONT_SYS;

    // 字体缓存（仅主线程使用；fileFontCache 允许存入 null 作为负缓存避免重复 IO）
    private final Map<String, Typeface> fileFontCache = new HashMap<>();
    private int idLockHour;
    private int idLockDate;
    private boolean lockIdsResolved;
    private Typeface cachedLockTypeface;
    private String cachedLockFontVar;
    private final ResolvedFont resolvedFontScratch = new ResolvedFont();

    // 反射缓存
    private Class<?> clsSic;
    private Class<?> clsStatusIconDisplayable;
    private Class<?> clsStatusBarIconView;
    private Class<?> clsModernView;
    private Class<?> clsMobileView;
    private Field fIsTopStatusBar;
    private Field fIsKeyguardStatusBar;
    private Field fIgnoredSlots;
    private Field fIconSpacing;
    private Field fAtomIslandWidth;
    private Field fAvoidTranslationX;
    private Field fIslandSafetyMargin;
    private Field fBatteryWidth;
    private Field fTriggerId;
    private Field fStatusIslandPolicy;
    private Field fCenterCutoutWidth;
    private Field fStateVisibleState;
    private Field fStateIslandAnim;
    private Field fSubId;
    private Field fDisplayLevel;
    private Field fTargetLevel;
    private Field fIsVirtual;
    private Field fIsStacked;
    private Field fDrawableId;
    private Field fImageViewResource;
    private Method mGetSlot;
    private Method mIsIconVisible;
    private Method mIsIconBlocked;
    private Method mDispGetSlot;
    private Method mDispIsIconVisible;
    private Method mDispIsIconBlocked;
    private Method mShouldShowByPolicy;
    private Method mGetStaticIconWidth;
    private Method mGetViewState;
    private Method mGetSubId;
    private Method mSetLevel;

    // 资源 ID 缓存（首次定位容器时解析一次）
    private int idMobileSignal;
    private int idMobileType;
    private int idSimpleType, idRow1, idRow2;
    private int idMobileHd;
    private int idMobileRoaming;
    private int idMobileRoamingSpace;
    private int idInoutContainer;
    private int idMobileIn;
    private int idMobileOut;
    private int idStatusBarViewStateTag;
    private boolean idsResolved;

    // 跟踪状态（均由主线程维护；hiddenIcons 同步化以防任意跨线程只读访问）
    private final WeakHashMap<ViewGroup, ContainerState> containers = new WeakHashMap<>();
    private final Set<View> hiddenIcons = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<>()));
    private final WeakHashMap<View, SignalRecord> signalRecords = new WeakHashMap<>();
    private final WeakHashMap<ImageView, WeakReference<ViewGroup>> trackedAuxViews = new WeakHashMap<>();
    private final WeakHashMap<ImageView, Integer> typeResIds = new WeakHashMap<>();
    private final SparseArray<String> typeLabelCache = new SparseArray<>();
    private final WeakHashMap<View, InoutRecord> blockedInoutViews = new WeakHashMap<>();
    private final WeakHashMap<View, TypeViewBinding> trackedTypeViews = new WeakHashMap<>();
    private volatile boolean hasTrackedAux;
    private volatile boolean hasBlockedInout;
    private volatile boolean hasTrackedTypeVis;

    // 重入守卫（主线程）
    private boolean bypassVisibleCheck;
    private boolean inInternalSetLevel;
    private boolean inInternalAuxUpdate;
    private boolean inInternalVisUpdate;
    private boolean inSqueezeRetry;

    SbSignalStack(XposedModule module) {
        this.module = module;
    }

    void install(ClassLoader cl) throws Throwable {
        load();
        Conf.subscribe(k -> {
            if (k != null && (k.startsWith("sb_signal_stack")
                    || "sb_capsule".equals(k)
                    || "sb_capsule_keyguard".equals(k)
                    || "sb_capsule_tint".equals(k))) {
                MAIN.post(() -> {
                    load();
                    Log.i(TAG, "sb signal stack: conf key=" + k + " enabled=" + enabled
                            + " hideType=" + hideType + " scale=" + typeScale + " font=" + typeFont);
                    refreshAll();
                });
            }
        });

        clsSic = cl.loadClass(SIC);
        clsModernView = cl.loadClass(MODERN_VIEW);
        clsMobileView = cl.loadClass(MOBILE_VIEW);
        Class<?> clsVivoSignal = cl.loadClass(VIVO_SIGNAL);

        fIsTopStatusBar = findField(clsSic, "mIsTopStatusBar");
        fIsKeyguardStatusBar = findField(clsSic, "mIsKeyguardStatusBar");
        fIgnoredSlots = findField(clsSic, "mIgnoredSlots");
        if (fIgnoredSlots == null || (fIsTopStatusBar == null && fIsKeyguardStatusBar == null)) {
            throw new NoSuchFieldException("StatusIconContainer target fields missing");
        }
        fIconSpacing = findField(clsSic, "mIconSpacing");
        fAtomIslandWidth = findField(clsSic, "mAtomIslandWidth");
        fAvoidTranslationX = findField(clsSic, "mAvoidTranslationX");
        fIslandSafetyMargin = findField(clsSic, "mIslandSafetyMargin");
        fBatteryWidth = findField(clsSic, "mBatteryWidth");
        fTriggerId = findField(clsSic, "mTriggerId");
        fStatusIslandPolicy = findField(clsSic, "mStatusIslandPolicy");
        if (fStatusIslandPolicy != null) {
            fCenterCutoutWidth = findField(fStatusIslandPolicy.getType(), "mCenterCutoutWidth");
        }
        mShouldShowByPolicy = findMethod(clsSic, "shouldShowByPolicy", String.class);
        mGetViewState = findMethod(clsSic, "getViewStateFromChild", View.class);
        try {
            Class<?> clsIconState = cl.loadClass(SIC + "$StatusIconState");
            fStateVisibleState = findField(clsIconState, "visibleState");
            fStateIslandAnim = findField(clsIconState, "islandAnimationStatus");
        } catch (Throwable t) {
            Log.w(TAG, "sb signal stack: StatusIconState fields unavailable", t);
        }
        try {
            clsStatusIconDisplayable = cl.loadClass(ICON_DISPLAYABLE);
            mDispGetSlot = clsStatusIconDisplayable.getMethod("getSlot");
            mDispIsIconVisible = clsStatusIconDisplayable.getMethod("isIconVisible");
            try {
                mDispIsIconBlocked = clsStatusIconDisplayable.getMethod("isIconBlocked");
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            Log.w(TAG, "sb signal stack: StatusIconDisplayable helpers unavailable", t);
        }
        try {
            clsStatusBarIconView = cl.loadClass(ICON_VIEW);
            mGetStaticIconWidth = findMethod(clsStatusBarIconView, "getStaticIconWidth");
        } catch (Throwable ignored) {
        }

        mGetSlot = findMethod(clsModernView, "getSlot");
        mIsIconVisible = findMethod(clsModernView, "isIconVisible");
        mIsIconBlocked = findMethod(clsModernView, "isIconBlocked");
        if (mIsIconBlocked == null) mIsIconBlocked = mDispIsIconBlocked;
        if (mGetSlot == null || mIsIconVisible == null) {
            throw new NoSuchMethodException("ModernStatusBarView slot/visibility methods missing");
        }

        mGetSubId = findMethod(clsMobileView, "getSubId");
        fSubId = findField(clsMobileView, "subId");

        mSetLevel = findMethod(clsVivoSignal, "setLevel", int.class, boolean.class, boolean.class);
        if (mSetLevel == null) {
            throw new NoSuchMethodException("VivoMobileSignal.setLevel(int, boolean, boolean) missing");
        }
        fDisplayLevel = findField(clsVivoSignal, "mDisplayLevel");
        fTargetLevel = findField(clsVivoSignal, "mTargetLevel");
        fIsVirtual = findField(clsVivoSignal, "mIsVirtual");
        fIsStacked = findField(clsVivoSignal, "mIsStacked");
        try {
            Class<?> clsAnimIv = cl.loadClass(ANIM_IV);
            fDrawableId = findField(clsAnimIv, "mDrawableId");
        } catch (Throwable t) {
            fDrawableId = findField(clsVivoSignal, "mDrawableId");
        }
        fImageViewResource = findField(ImageView.class, "mResource");

        // Hook 1: StatusIconContainer.onMeasure(int, int)
        Method mOnMeasure = clsSic.getDeclaredMethod("onMeasure", int.class, int.class);
        module.hook(mOnMeasure).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object self = chain.getThisObject();
            ViewGroup container = self instanceof ViewGroup ? (ViewGroup) self : null;
            boolean target = container != null && isTargetContainer(container);
            if (target) {
                try {
                    int wSpec = chain.getArg(0) instanceof Integer ? (Integer) chain.getArg(0) : 0;
                    syncContainer(container, resolveMeasureContainerWidth(wSpec));
                } catch (Throwable t) {
                    Log.w(TAG, "sb signal stack: onMeasure pre-sync failed", t);
                }
            }
            Object result = chain.proceed();
            if (target) {
                try {
                    // 兼容 SbCapsule.onMeasure 位于内层 hook 时在 chain.proceed() 中补回 "mobile" 忽略槽位
                    ContainerState st = containers.get(container);
                    if (st != null && ((st.active && isSlotIgnored(container, SLOT_MOBILE))
                            || (st.simpleSlot != null && isSlotIgnored(container, SIMPLE_TYPE)))) {
                        restoreContainer(container, st, "ignored-post-measure");
                        scheduleSync(container);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "sb signal stack: onMeasure post-check failed", t);
                }
            }
            return result;
        });

        // Hook 2: StatusIconContainer.calculateIconTranslations()
        Method mCalcTrans = findMethod(clsSic, "calculateIconTranslations");
        if (mCalcTrans != null) {
            module.hook(mCalcTrans).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                if (!(self instanceof ViewGroup)) {
                    return chain.proceed();
                }
                ViewGroup container = (ViewGroup) self;
                boolean target = isTargetContainer(container);
                boolean topBar = target && isTopBar(container);
                ContainerState st = null;
                int prevIslandAnim = 0;
                boolean canFallbackSqueeze = false;

                if (target && !inSqueezeRetry) {
                    try {
                        boolean layoutChanged = syncContainer(container, container.getWidth());
                        st = containers.get(container);
                        if (layoutChanged && st != null && st.active && st.primaryView != null) {
                            remeasureAndRelayoutPrimary(container, st.primaryView);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "sb signal stack: calculateIconTranslations sync failed", t);
                    }
                    if (st == null) st = containers.get(container);
                    if (topBar && st != null && st.active && !st.squeezeHideType
                            && st.primaryView != null && st.primaryType != null
                            && st.primaryType.getVisibility() == View.VISIBLE) {
                        Object iconState = getViewState(container, st.primaryView);
                        if (iconState != null) {
                            prevIslandAnim = readFieldInt(iconState, fStateIslandAnim, 0);
                            canFallbackSqueeze = true;
                        }
                    }
                }

                Object result = chain.proceed();

                if (canFallbackSqueeze && !inSqueezeRetry) {
                    try {
                        Object iconState = getViewState(container, st.primaryView);
                        if (iconState != null && isPrimaryHiddenBySystem(iconState)) {
                            int visState = readFieldInt(iconState, fStateVisibleState, STATE_ICON);
                            int islandAnim = readFieldInt(iconState, fStateIslandAnim, 0);
                            st.squeezeHideType = true;
                            st.lastAllowType = false;
                            if (!Float.isNaN(st.lastAvailW)) {
                                st.squeezeFallbackMinAvailW = Math.max(st.squeezeFallbackMinAvailW, st.lastAvailW);
                            }
                            hidePrimaryTypeForSqueeze(container, st);
                            remeasureAndRelayoutPrimary(container, st.primaryView);
                            if (fStateIslandAnim != null) {
                                try {
                                    fStateIslandAnim.setInt(iconState, prevIslandAnim);
                                } catch (Throwable ignored) {
                                }
                            }
                            Log.i(TAG, "sb signal stack: squeezeHideType=true (post-calc fallback vis="
                                    + visState + " islandAnim=" + islandAnim + ")");
                            inSqueezeRetry = true;
                            try {
                                result = chain.proceed();
                            } finally {
                                inSqueezeRetry = false;
                            }
                            scheduleRelayout(container);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "sb signal stack: calculateIconTranslations post-check failed", t);
                    }
                }
                return result;
            });
        }

        // Hook 3: ModernStatusBarView.isIconVisible()
        module.hook(mIsIconVisible).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object self = chain.getThisObject();
            if (!bypassVisibleCheck && self instanceof View && hiddenIcons.contains(self)) {
                return Boolean.FALSE;
            }
            return chain.proceed();
        });

        // Hook 4: VivoMobileSignal.setLevel(int level, boolean isTheme, boolean isVirtual)
        module.hook(mSetLevel).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            if (inInternalSetLevel) return result;
            Object self = chain.getThisObject();
            if (!(self instanceof ImageView)) return result;
            try {
                int level = chain.getArg(0) instanceof Integer ? (Integer) chain.getArg(0) : 0;
                boolean isTheme = Boolean.TRUE.equals(chain.getArg(1));
                boolean isVirtual = Boolean.TRUE.equals(chain.getArg(2));
                onSignalLevelChanged((ImageView) self, level, isTheme, isVirtual);
            } catch (Throwable t) {
                Log.w(TAG, "sb signal stack: setLevel hook failed", t);
            }
            return result;
        });

        // Hook 5: ImageView.setImageResource(int) — 追踪 #mobile_type 资源 ID 映射与 #mobile_roaming 更新，
        // 无 R8 混淆类名依赖，确保卡 1/卡 2 制式或漫游图标变更时立即同步到宿主。
        try {
            Method mSetImgRes = ImageView.class.getDeclaredMethod("setImageResource", int.class);
            module.hook(mSetImgRes).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                if (inInternalAuxUpdate || Thread.currentThread() != MAIN_THREAD) return result;
                Object self = chain.getThisObject();
                if (!(self instanceof ImageView)) return result;
                ImageView iv = (ImageView) self;
                int resId = chain.getArg(0) instanceof Integer ? (Integer) chain.getArg(0) : 0;

                boolean isTypeView = (idMobileType != 0 && iv.getId() == idMobileType)
                        || (idSimpleType != 0 && iv.getId() == idSimpleType);
                if (isTypeView) {
                    if (resId != 0) {
                        typeResIds.put(iv, resId);
                    } else {
                        typeResIds.remove(iv);
                    }
                }

                if (hasTrackedTypeVis) {
                    TypeViewBinding tb = trackedTypeViews.get(iv);
                    if (tb != null && tb.state.active) {
                        if (resId != 0) {
                            typeResIds.put(iv, resId);
                        } else {
                            typeResIds.remove(iv);
                        }
                        if (tb.isPrimary) {
                            tb.state.origPrimaryTypeResId = resId;
                            tb.state.origPrimaryTypeDrawable = iv.getDrawable();
                            tb.state.typeDrawableReplaced = false;
                        }
                    }
                }

                if (hasTrackedAux) {
                    WeakReference<ViewGroup> ref = trackedAuxViews.get(iv);
                    if (ref != null) {
                        ViewGroup c = ref.get();
                        if (c != null) scheduleSync(c);
                    }
                }
                return result;
            });
        } catch (Throwable t) {
            Log.w(TAG, "sb signal stack: ImageView.setImageResource hook unavailable", t);
        }

        // Hook 6: View.setVisibility(int) — 堆叠生效期间拦截已登记的 #inout_container / #mobile_in / #mobile_out
        // （强制保持 GONE 并记录最新原始可见性供退出时无损还原），同时跟踪 #mobile_type 外部可见性变更避免 Wi-Fi 态闪烁。
        try {
            Method mSetVis = View.class.getDeclaredMethod("setVisibility", int.class);
            module.hook(mSetVis).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if ((!hasBlockedInout && !hasTrackedTypeVis)
                        || inInternalVisUpdate
                        || inInternalAuxUpdate
                        || Thread.currentThread() != MAIN_THREAD) {
                    return chain.proceed();
                }
                Object self = chain.getThisObject();
                if (!(self instanceof View)) return chain.proceed();
                View v = (View) self;
                int reqVis = chain.getArg(0) instanceof Integer ? (Integer) chain.getArg(0) : View.GONE;

                if (hasBlockedInout) {
                    InoutRecord rec = blockedInoutViews.get(v);
                    if (rec != null) {
                        rec.origVisibility = reqVis;
                        if (reqVis != View.GONE) {
                            if (v.getVisibility() == View.GONE) {
                                return null;
                            }
                            return chain.proceed(new Object[]{View.GONE});
                        }
                        return chain.proceed();
                    }
                }

                if (hasTrackedTypeVis) {
                    TypeViewBinding tb = trackedTypeViews.get(v);
                    if (tb != null && tb.state.active) {
                        ViewGroup c = tb.containerRef.get();
                        if (tb.isPrimary) {
                            tb.state.origPrimaryTypeVis = reqVis;
                            if (!tb.state.lastAllowType && reqVis != View.GONE) {
                                if (v.getVisibility() == View.GONE) {
                                    return null;
                                }
                                return chain.proceed(new Object[]{View.GONE});
                            }
                            Object res = chain.proceed();
                            if (c != null) scheduleSync(c);
                            return res;
                        } else {
                            Object res = chain.proceed();
                            if (c != null) scheduleSync(c);
                            return res;
                        }
                    }
                }

                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "sb signal stack: View.setVisibility hook unavailable", t);
        }

        Log.i(TAG, "sb signal stack: installed (enabled=" + enabled + ")");
    }

    private void load() {
        enabled = "1".equals(Conf.get(PROP_ON, "0").trim());
        if (!enabled && dataSim != null) {
            dataSim.detach(dataChanged);
            dataSim = null;
        }
        hideType = "1".equals(Conf.get(PROP_HIDE_TYPE, "0").trim());
        typeScale = parseTypeScale(Conf.get(PROP_TYPE_SCALE, String.valueOf(TYPE_SCALE_DEFAULT)));
        String font = Conf.get(PROP_TYPE_FONT, FONT_SYS).trim();
        typeFont = font.isEmpty() ? FONT_SYS : font;
    }

    private static int parseTypeScale(String raw) {
        if (raw == null) return TYPE_SCALE_DEFAULT;
        String s = raw.trim();
        if (s.isEmpty()) return TYPE_SCALE_DEFAULT;
        try {
            float v = Float.parseFloat(s);
            if (!Float.isFinite(v)) return TYPE_SCALE_DEFAULT;
            int rounded = Math.round(v);
            return Math.max(TYPE_SCALE_MIN, Math.min(TYPE_SCALE_MAX, rounded));
        } catch (Throwable ignored) {
            return TYPE_SCALE_DEFAULT;
        }
    }

    /**
     * 解析当前网络制式字体到 out（复用对象，零分配）：
     * - "sys"：系统默认无衬线中等字重（540）；
     * - "lock"：参考 NcHeader 从锁屏时钟 TextView（hour / date）读取 Typeface 与可变轴，安全回退默认；
     * - 其他单文件名：从 /system/fonts/<filename> 加载并写入 HashMap 缓存（含负缓存防重复 IO），严格防路径穿越。
     */
    private void resolveTypeFont(ViewGroup container, ResolvedFont out) {
        String key = typeFont;
        if (key == null || key.isEmpty() || FONT_SYS.equals(key)) {
            out.typeface = NetworkTypeDrawable.DEFAULT_TYPEFACE;
            out.variationSettings = null;
            return;
        }
        if (FONT_LOCK.equals(key)) {
            TextView lockTv = findLockClockView(container);
            if (lockTv != null) {
                Typeface tf = lockTv.getTypeface();
                if (tf != null) {
                    cachedLockTypeface = tf;
                    cachedLockFontVar = lockTv.getFontVariationSettings();
                }
            }
            if (cachedLockTypeface != null) {
                out.typeface = cachedLockTypeface;
                out.variationSettings = cachedLockFontVar;
            } else {
                out.typeface = NetworkTypeDrawable.DEFAULT_TYPEFACE;
                out.variationSettings = null;
            }
            return;
        }
        Typeface fileTf = loadSystemFontFile(key);
        out.typeface = fileTf != null ? fileTf : NetworkTypeDrawable.DEFAULT_TYPEFACE;
        out.variationSettings = null;
    }

    private TextView findLockClockView(ViewGroup container) {
        resolveLockIdsIfNeeded(container);
        if (idLockHour == 0 && idLockDate == 0) return null;
        TextView tv = findLockClockInRoot(container);
        if (tv != null) return tv;
        for (ViewGroup other : containers.keySet()) {
            if (other == null || other == container) continue;
            if (!isKeyguardBar(other)) continue;
            tv = findLockClockInRoot(other);
            if (tv != null) return tv;
        }
        return null;
    }

    private TextView findLockClockInRoot(View anchor) {
        if (anchor == null) return null;
        View root = anchor.getRootView();
        if (root == null) return null;
        if (idLockHour != 0) {
            View v = root.findViewById(idLockHour);
            if (v instanceof TextView) return (TextView) v;
        }
        if (idLockDate != 0) {
            View v = root.findViewById(idLockDate);
            if (v instanceof TextView) return (TextView) v;
        }
        return null;
    }

    private void resolveLockIdsIfNeeded(View anchor) {
        if (lockIdsResolved || anchor == null) return;
        lockIdsResolved = true;
        try {
            Resources res = anchor.getResources();
            idLockHour = res.getIdentifier("hour", "id", SYSUI_PLUGIN);
            idLockDate = res.getIdentifier("date", "id", SYSUI_PLUGIN);
            if (idLockHour == 0 && idLockDate == 0) {
                Context ctx = anchor.getContext();
                if (ctx != null) {
                    try {
                        Context pluginCtx = ctx.createPackageContext(SYSUI_PLUGIN, Context.CONTEXT_IGNORE_SECURITY);
                        Resources pluginRes = pluginCtx.getResources();
                        idLockHour = pluginRes.getIdentifier("hour", "id", SYSUI_PLUGIN);
                        idLockDate = pluginRes.getIdentifier("date", "id", SYSUI_PLUGIN);
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (idLockHour == 0) {
                idLockHour = res.getIdentifier("hour", "id", SYSUI);
            }
            if (idLockDate == 0) {
                idLockDate = res.getIdentifier("date", "id", SYSUI);
            }
        } catch (Throwable ignored) {
        }
    }

    private Typeface loadSystemFontFile(String name) {
        if (name == null || name.isEmpty()
                || name.indexOf('/') >= 0
                || name.indexOf('\\') >= 0
                || name.contains("..")
                || !name.matches("[A-Za-z0-9_.-]+")) {
            return null;
        }
        if (fileFontCache.containsKey(name)) {
            return fileFontCache.get(name);
        }
        Typeface tf = null;
        try {
            File f = resolveSystemFontPath(name);
            if (f != null && f.isFile()) {
                tf = new Typeface.Builder(f).build();
                if (tf == null) {
                    tf = Typeface.createFromFile(f);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "sb signal stack: font load failed: " + name, t);
        }
        fileFontCache.put(name, tf);
        return tf;
    }

    private static File resolveSystemFontPath(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".ttf") || lower.endsWith(".otf") || lower.endsWith(".ttc")) {
            return new File("/system/fonts/" + name);
        }
        File ttf = new File("/system/fonts/" + name + ".ttf");
        if (ttf.isFile()) return ttf;
        File otf = new File("/system/fonts/" + name + ".otf");
        if (otf.isFile()) return otf;
        return new File("/system/fonts/" + name);
    }

    private final Runnable dataChanged = this::refreshAll;
    private SbDataSim dataSim;

    private void monitorData(Context context) {
        if (dataSim != null) return;
        dataSim = SbDataSim.attach(context, dataChanged);
    }

    private boolean isCellularDataActive(ViewGroup container) {
        return dataSim != null && dataSim.cellular() && !hasVisibleWifiSlot(container);
    }

    private boolean hasVisibleWifiSlot(ViewGroup container) {
        int n = container.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = container.getChildAt(i);
            if (!clsModernView.isInstance(child)) continue;
            if (!SLOT_WIFI.equals(getSlot(child))) continue;
            if (origIconVisible(child) && !isIconBlocked(child)) {
                return true;
            }
        }
        return false;
    }

    private void refreshAll() {
        if (containers.isEmpty()) return;
        ViewGroup[] list = containers.keySet().toArray(new ViewGroup[0]);
        for (ViewGroup c : list) {
            if (c == null) continue;
            try {
                syncContainer(c);
                c.requestLayout();
                c.invalidate();
            } catch (Throwable t) {
                Log.w(TAG, "sb signal stack: refreshAll container failed", t);
            }
        }
    }

    private void scheduleSync(ViewGroup container) {
        ContainerState st = containers.get(container);
        if (st == null || st.syncPending) return;
        st.syncPending = true;
        MAIN.post(() -> {
            st.syncPending = false;
            if (!container.isAttachedToWindow()) return;
            try {
                boolean layoutChanged = syncContainer(container);
                if (layoutChanged) {
                    container.requestLayout();
                }
                container.invalidate();
            } catch (Throwable t) {
                Log.w(TAG, "sb signal stack: scheduled sync failed", t);
            }
        });
    }

    private void onSignalLevelChanged(ImageView signalView, int level, boolean isTheme, boolean isVirtual) {
        SignalRecord rec = signalRecords.get(signalView);
        if (rec == null) {
            rec = new SignalRecord();
            signalRecords.put(signalView, rec);
        }
        if (!isTheme || !rec.recorded) {
            rec.level = level;
            rec.isVirtual = isVirtual;
            rec.recorded = true;
        }

        ViewGroup container = findOwningContainer(signalView);
        if (container == null || !isTargetContainer(container)) return;

        ContainerState st = containers.get(container);
        if (st == null || !st.active) {
            if (enabled) scheduleSync(container);
            return;
        }

        if (signalView == st.primarySignal || signalView == st.secondarySignal) {
            int l1 = readSignalLevel(st.primarySignal);
            int l2 = readSignalLevel(st.secondarySignal);
            applyStackedDrawable(st, l1, l2);
        }
    }

    private void scheduleRelayout(ViewGroup container) {
        ContainerState st = containers.get(container);
        if (st == null || st.relayoutPending) return;
        st.relayoutPending = true;
        MAIN.post(() -> {
            st.relayoutPending = false;
            if (container.isAttachedToWindow()) {
                container.requestLayout();
            }
        });
    }

    /**
     * 同步指定 StatusIconContainer 的双卡堆叠状态。
     * 返回 true 表示修改了可见性集合或子视图 LayoutParams，需要重新布局。
     */
    private boolean syncContainer(ViewGroup container) {
        return syncContainer(container, container.getWidth());
    }

    private boolean syncContainer(ViewGroup container, int containerW) {
        ContainerState st = containers.get(container);
        if (st == null) {
            st = new ContainerState();
            containers.put(container, st);
        }
        resolveIdsIfNeeded(container);

        if (!enabled) {
            return restoreContainer(container, st, "disabled");
        }
        // 模式切换时经典与精简视图可能短暂共存。以当前容器实际显示的槽为准。
        View stacked = null, simpleType = null;
        View first = null;
        View second = null;
        int count = 0;
        int n = container.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = container.getChildAt(i);
            if (idRow1 != 0 && clsModernView.isInstance(child) && !clsMobileView.isInstance(child)) {
                String slot = getSlot(child);
                if (STACKED.equals(slot) && origIconVisible(child) && !isIconBlocked(child)) stacked = child;
                if (SIMPLE_TYPE.equals(slot)) simpleType = child;
                continue;
            }
            if (!clsMobileView.isInstance(child)) continue;
            if (!SLOT_MOBILE.equals(getSlot(child))) continue;
            if (!origIconVisible(child)) continue;
            if (isIconBlocked(child)) continue;
            count++;
            if (count == 1) {
                first = child;
            } else if (count == 2) {
                second = child;
            }
        }

        if (stacked != null) {
            boolean changed = restoreClassic(container, st, "native-stack");
            return syncSimple(container, st, stacked, simpleType) | changed;
        }
        boolean layoutChanged = restoreSimple(st);
        if (isSlotIgnored(container, SLOT_MOBILE)) {
            return restoreClassic(container, st, "ignored") | layoutChanged;
        }
        if (count != 2 || first == null || second == null) {
            return restoreClassic(container, st, "not-dual") | layoutChanged;
        }
        int id1 = getSubId(first), id2 = getSubId(second);
        if (!SbDataSim.dual(id1, id2))
            return restoreClassic(container, st, "subscriptions-changing") | layoutChanged;
        monitorData(container.getContext());

        if (SbDataSim.compareSlots(safeSlotIndex(id1), id1, safeSlotIndex(id2), id2) > 0) {
            View tmp = first;
            first = second;
            second = tmp;
        }

        // 若宿主或副卡视图实例发生更换，先完整还原旧宿主与旧副卡
        if (st.active && (st.primaryView != first || st.secondaryView != second)) {
            layoutChanged |= restoreContainer(container, st, "views-changed");
        }

        if (!st.active) {
            if (!bindViews(container, st, first, second)) {
                return layoutChanged;
            }
            st.active = true;
            hiddenIcons.add(second);
            layoutChanged = true;
            Log.i(TAG, "sb signal stack: active top=" + isTopBar(container)
                    + " kg=" + isKeyguardBar(container)
                    + " sub1=" + getSubId(first) + " sub2=" + getSubId(second));
        } else if (hiddenIcons.add(second)) {
            layoutChanged = true;
        }

        int l1 = readSignalLevel(st.primarySignal);
        int l2 = readSignalLevel(st.secondarySignal);
        applyStackedDrawable(st, l1, l2);

        layoutChanged |= syncAuxViews(container, st, containerW);
        return layoutChanged;
    }

    /** 原生精简模式自行处理信号、卡序、卫星、无服务和制式显隐。仅对双实体卡应用用户的制式设置。 */
    private boolean syncSimple(ViewGroup container, ContainerState st, View stacked, View slot) {
        if (slot == null || isSlotIgnored(container, STACKED) || isSlotIgnored(container, SIMPLE_TYPE)) {
            return restoreSimple(st);
        }
        NetworkType action = NetworkType.forSimple(isStackedRow(stacked, idRow1) && isStackedRow(stacked, idRow2),
                hideType, typeScale, typeFont);
        if (action == NetworkType.NATIVE) return restoreSimple(st);
        boolean changed = st.simpleSlot != slot && restoreSimple(st);
        st.simpleSlot = slot;
        if (action == NetworkType.HIDE) {
            changed |= restoreSimpleImage(st);
            return hiddenIcons.add(slot) | changed;
        }
        changed |= hiddenIcons.remove(slot);
        ImageView image = findImageView(slot, idSimpleType);
        if (image != st.simpleImage) changed |= restoreSimpleImage(st);
        if (image == null || !origIconVisible(slot) || isIconBlocked(slot)) {
            return restoreSimpleImage(st) | changed;
        }
        // 不猜测这张图属于第几张卡。SimpleNetworkTypeView 已按默认数据卡解析出唯一资源。
        Drawable current = image.getDrawable();
        if (current == null) return restoreSimpleImage(st) | changed;
        if (current != st.networkTypeDrawable) {
            // AnimatedImageView 在 setImageDrawable 后把 hashCode 写入 mDrawableId。
            int resource = readTypeResId(image);
            if (resource == 0) resource = readFieldInt(image, fDrawableId, 0);
            String label = resolveNetworkLabel(image.getResources(), resource);
            if (label == null) return restoreSimpleImage(st) | changed;
            st.simpleOriginalResId = resource;
            st.simpleOriginal = current;
            st.simpleImage = image;
            registerAuxView(image, container);
            if (st.networkTypeDrawable == null)
                st.networkTypeDrawable = new NetworkTypeDrawable(image.getResources().getDisplayMetrics().density);
            st.networkTypeDrawable.setLabel(label);
            changed = true;
        }
        NetworkTypeDrawable text = st.networkTypeDrawable;
        int width = text.getIntrinsicWidth(), height = text.getIntrinsicHeight();
        text.updateDensity(image.getResources().getDisplayMetrics().density);
        resolveTypeFont(container, resolvedFontScratch);
        changed |= text.setStyle(typeScale, resolvedFontScratch.typeface, resolvedFontScratch.variationSettings);
        // wrap_content 的 ImageView 会缓存固有尺寸。仅尺寸变化时重新挂载，避免重复测量。
        boolean resized = width != text.getIntrinsicWidth() || height != text.getIntrinsicHeight();
        if (current != text || resized) {
            if (current == text) image.setImageDrawable(null);
            resetAnimatedDrawableId(image);
            image.setImageDrawable(text);
            if (image.getImageTintList() != null) text.setTintList(image.getImageTintList());
            if (image.getColorFilter() != null) text.setColorFilter(image.getColorFilter());
            changed = true;
        }
        return changed;
    }

    private boolean isStackedRow(View root, int id) {
        View row = id == 0 ? null : root.findViewById(id);
        return row != null && row.getVisibility() == View.VISIBLE && readFieldBool(row, fIsStacked);
    }

    private boolean restoreSimpleImage(ContainerState st) {
        ImageView image = st.simpleImage;
        if (image == null) return false;
        trackedAuxViews.remove(image);
        hasTrackedAux = !trackedAuxViews.isEmpty();
        // 绑定器可能刚刚更新了制式，绝不把旧资源覆盖回去。
        boolean replaced = image.getDrawable() == st.networkTypeDrawable;
        if (replaced) {
            resetAnimatedDrawableId(image);
            inInternalAuxUpdate = true;
            try {
                image.setImageResource(st.simpleOriginalResId);
                if (image.getDrawable() == null) image.setImageDrawable(st.simpleOriginal);
            } finally {
                inInternalAuxUpdate = false;
            }
        }
        st.simpleImage = null;
        st.simpleOriginal = null;
        st.simpleOriginalResId = 0;
        return replaced;
    }

    private boolean restoreSimple(ContainerState st) {
        if (st.simpleSlot == null) return false;
        boolean changed = hiddenIcons.remove(st.simpleSlot);
        st.simpleSlot = null;
        return restoreSimpleImage(st) | changed;
    }

    private boolean bindViews(ViewGroup container, ContainerState st, View primary, View secondary) {
        ImageView pSig = findImageView(primary, idMobileSignal);
        ImageView sSig = findImageView(secondary, idMobileSignal);
        if (pSig == null || sSig == null) return false;

        ViewParent sigParent = pSig.getParent();
        if (!(sigParent instanceof View)) return false;

        st.primaryView = primary;
        st.secondaryView = secondary;
        st.primarySignal = pSig;
        st.secondarySignal = sSig;
        st.signalRow = (View) sigParent;
        st.primaryType = findImageView(primary, idMobileType);
        st.secondaryType = findImageView(secondary, idMobileType);
        st.primaryHd = findImageView(primary, idMobileHd);
        st.primaryRoaming = findImageView(primary, idMobileRoaming);
        st.secondaryRoaming = findImageView(secondary, idMobileRoaming);
        st.primaryRoamingSpace = idMobileRoamingSpace != 0 ? primary.findViewById(idMobileRoamingSpace) : null;
        st.secondaryRoamingSpace = idMobileRoamingSpace != 0 ? secondary.findViewById(idMobileRoamingSpace) : null;
        st.primaryInoutContainer = idInoutContainer != 0 ? primary.findViewById(idInoutContainer) : null;
        st.primaryMobileIn = idMobileIn != 0 ? primary.findViewById(idMobileIn) : null;
        st.primaryMobileOut = idMobileOut != 0 ? primary.findViewById(idMobileOut) : null;
        st.secondaryInoutContainer = idInoutContainer != 0 ? secondary.findViewById(idInoutContainer) : null;
        st.secondaryMobileIn = idMobileIn != 0 ? secondary.findViewById(idMobileIn) : null;
        st.secondaryMobileOut = idMobileOut != 0 ? secondary.findViewById(idMobileOut) : null;

        // 快照原始 LayoutParams / ScaleType / Drawable / Visibility 以便退出堆叠时无损还原
        st.origSignalDrawable = pSig.getDrawable();
        ViewGroup.LayoutParams rowLp = st.signalRow.getLayoutParams();
        st.origSignalRowMarginStart = rowLp instanceof ViewGroup.MarginLayoutParams
                ? ((ViewGroup.MarginLayoutParams) rowLp).getMarginStart() : 0;
        st.origSignalRowGravity = rowLp instanceof FrameLayout.LayoutParams
                ? ((FrameLayout.LayoutParams) rowLp).gravity : -1;

        if (st.primaryType != null) {
            ViewGroup.LayoutParams typeLp = st.primaryType.getLayoutParams();
            st.origTypeWidth = typeLp != null ? typeLp.width : ViewGroup.LayoutParams.WRAP_CONTENT;
            st.origTypeHeight = typeLp != null ? typeLp.height : ViewGroup.LayoutParams.WRAP_CONTENT;
            st.origTypeGravity = typeLp instanceof FrameLayout.LayoutParams
                    ? ((FrameLayout.LayoutParams) typeLp).gravity : -1;
            st.origTypeMarginStart = typeLp instanceof ViewGroup.MarginLayoutParams
                    ? ((ViewGroup.MarginLayoutParams) typeLp).getMarginStart() : 0;
            st.origTypeScaleType = st.primaryType.getScaleType();
            st.origPrimaryTypeVis = st.primaryType.getVisibility();
            st.origPrimaryTypeResId = readTypeResId(st.primaryType);
            Drawable curTypeD = st.primaryType.getDrawable();
            st.origPrimaryTypeDrawable = curTypeD instanceof NetworkTypeDrawable ? null : curTypeD;
            st.typeDrawableReplaced = false;
        }
        if (st.primaryHd != null) {
            ViewGroup.LayoutParams hdLp = st.primaryHd.getLayoutParams();
            st.origHdGravity = hdLp instanceof FrameLayout.LayoutParams
                    ? ((FrameLayout.LayoutParams) hdLp).gravity : -1;
            st.origHdMarginStart = hdLp instanceof ViewGroup.MarginLayoutParams
                    ? ((ViewGroup.MarginLayoutParams) hdLp).getMarginStart() : 0;
        }
        st.layoutSaved = true;

        registerAuxView(st.primaryType, container);
        registerAuxView(st.secondaryType, container);
        registerAuxView(st.primaryRoaming, container);
        registerAuxView(st.secondaryRoaming, container);

        if (st.primaryType != null) {
            trackedTypeViews.put(st.primaryType, new TypeViewBinding(container, st, true));
            hasTrackedTypeVis = true;
        }
        if (st.secondaryType != null) {
            trackedTypeViews.put(st.secondaryType, new TypeViewBinding(container, st, false));
            hasTrackedTypeVis = true;
        }

        // 立即隐藏并拦截宿主与副卡的上下数据箭头，避免占位或流量活跃时露出
        hideAndBlockInout(st.primaryInoutContainer);
        hideAndBlockInout(st.primaryMobileIn);
        hideAndBlockInout(st.primaryMobileOut);
        hideAndBlockInout(st.secondaryInoutContainer);
        hideAndBlockInout(st.secondaryMobileIn);
        hideAndBlockInout(st.secondaryMobileOut);
        return true;
    }

    private void registerAuxView(ImageView iv, ViewGroup container) {
        if (iv == null) return;
        WeakReference<ViewGroup> prev = trackedAuxViews.get(iv);
        if (prev == null || prev.get() != container) {
            trackedAuxViews.put(iv, new WeakReference<>(container));
            hasTrackedAux = true;
        }
    }

    private void applyStackedDrawable(ContainerState st, int level1, int level2) {
        ImageView pSig = st.primarySignal;
        if (pSig == null) return;
        float density = pSig.getResources().getDisplayMetrics().density;
        StackedSignalDrawable d = st.stackedDrawable;
        if (d == null) {
            d = new StackedSignalDrawable(density);
            st.stackedDrawable = d;
        } else {
            d.updateDensity(density);
        }
        boolean levelsChanged = d.setLevels(level1, level2);
        if (pSig.getDrawable() != d) {
            // 绕过 AnimatedImageView.setImageDrawable 的 mDrawableId == drawable.hashCode() 判重缓存
            resetAnimatedDrawableId(pSig);
            pSig.setImageDrawable(d);
            ColorStateList tint = pSig.getImageTintList();
            if (tint != null) {
                d.setTintList(tint);
            }
        } else if (levelsChanged) {
            pSig.invalidate();
        }
    }

    /**
     * 同步宿主上下数据箭头隐藏、漫游标识、#mobile_type（仅实际走移动数据时显示，顶栏受原子岛挤压时优先临时隐藏以保留堆叠信号格）、
     * #vivo_mobile_hd 右移防重叠。
     */
    private boolean syncAuxViews(ViewGroup container, ContainerState st, int containerW) {
        boolean changed = false;
        Resources res = container.getResources();
        float dp = res.getDisplayMetrics().density;

        // 0. 确保宿主与副卡的上下数据箭头始终为 GONE，彻底消除信号图标左侧空白与流量闪烁
        changed |= hideAndBlockInout(st.primaryInoutContainer);
        changed |= hideAndBlockInout(st.primaryMobileIn);
        changed |= hideAndBlockInout(st.primaryMobileOut);
        changed |= hideAndBlockInout(st.secondaryInoutContainer);
        changed |= hideAndBlockInout(st.secondaryMobileIn);
        changed |= hideAndBlockInout(st.secondaryMobileOut);

        // 信号格始终保持在 FrameLayout 最左侧（marginStart = 0），并与 #mobile_type 共用同一垂直对齐基准
        changed |= applyFrameGravityAndMarginStart(st.signalRow, Gravity.START | Gravity.CENTER_VERTICAL, 0);

        // 1. 同步漫游 R（卡 1 或卡 2 任一漫游则宿主显示，位于最左侧独立 FrameLayout 天然不重叠；
        //    先于制式挤压测算执行，确保 measureRoamingWidth 反映本帧真实漫游宽度）
        ImageView pRoam = st.primaryRoaming;
        ImageView sRoam = st.secondaryRoaming;
        if (pRoam != null) {
            if (st.roamingMirrored && pRoam.getDrawable() != st.mirroredRoamingClone) {
                st.roamingMirrored = false;
                st.mirroredRoamingSource = null;
                st.mirroredRoamingClone = null;
                st.origPrimaryRoamingDrawable = null;
            }
            boolean primaryRoamOwn = st.roamingMirrored
                    ? (st.origPrimaryRoamingVis == View.VISIBLE)
                    : (pRoam.getVisibility() == View.VISIBLE);
            boolean secondaryRoamOwn = sRoam != null && sRoam.getVisibility() == View.VISIBLE;

            if (!primaryRoamOwn && secondaryRoamOwn) {
                Drawable sRoamDrawable = sRoam.getDrawable();
                if (!st.roamingMirrored) {
                    st.origPrimaryRoamingVis = pRoam.getVisibility();
                    st.origPrimaryRoamingDrawable = pRoam.getDrawable();
                    st.origPrimaryRoamingSpaceVis = st.primaryRoamingSpace != null
                            ? st.primaryRoamingSpace.getVisibility() : View.GONE;
                    st.roamingMirrored = true;
                }
                if (sRoamDrawable != null && (st.mirroredRoamingSource != sRoamDrawable || st.mirroredRoamingClone == null)) {
                    st.mirroredRoamingSource = sRoamDrawable;
                    st.mirroredRoamingClone = cloneDrawable(sRoamDrawable, res);
                }
                inInternalAuxUpdate = true;
                try {
                    if (st.mirroredRoamingClone != null && pRoam.getDrawable() != st.mirroredRoamingClone) {
                        pRoam.setImageDrawable(st.mirroredRoamingClone);
                        changed = true;
                    }
                    if (pRoam.getVisibility() != View.VISIBLE) {
                        pRoam.setVisibility(View.VISIBLE);
                        changed = true;
                    }
                    if (st.primaryRoamingSpace != null) {
                        int wantSpaceVis = st.secondaryRoamingSpace != null
                                ? st.secondaryRoamingSpace.getVisibility() : View.VISIBLE;
                        if (st.primaryRoamingSpace.getVisibility() != wantSpaceVis) {
                            st.primaryRoamingSpace.setVisibility(wantSpaceVis);
                            changed = true;
                        }
                    }
                } finally {
                    inInternalAuxUpdate = false;
                }
            } else if (st.roamingMirrored) {
                changed |= restoreMirroredRoaming(st);
            }
        }

        int stackedW = st.stackedDrawable != null
                ? st.stackedDrawable.getIntrinsicWidth()
                : Math.round(StackedSignalDrawable.WIDTH_DP * dp);
        int stackedH = st.stackedDrawable != null
                ? st.stackedDrawable.getIntrinsicHeight()
                : Math.round(StackedSignalDrawable.HEIGHT_DP * dp);
        int signalRowW = stackedW;

        boolean typeShowing = false;
        int typeRightEdge = signalRowW;

        // 2. 同步 #mobile_type：严格按数据网络三态显隐；顶栏受原子岛挤压放不下完整宽度时优先临时隐藏制式以保留堆叠信号格
        ImageView pType = st.primaryType;
        ImageView sType = st.secondaryType;
        if (pType != null) {
            // 若系统外部直接重写了 primaryType 的 Drawable（非本模块接管的 Drawable），刷新原始快照
            Drawable curPrimaryDrawable = pType.getDrawable();
            if (st.typeDrawableReplaced
                    && curPrimaryDrawable != st.networkTypeDrawable
                    && curPrimaryDrawable != st.mirroredTypeClone) {
                st.origPrimaryTypeDrawable = curPrimaryDrawable instanceof NetworkTypeDrawable
                        ? null : curPrimaryDrawable;
                st.origPrimaryTypeResId = readTypeResId(pType);
                st.typeDrawableReplaced = false;
            } else if (!st.typeDrawableReplaced) {
                if (curPrimaryDrawable != null && !(curPrimaryDrawable instanceof NetworkTypeDrawable)) {
                    st.origPrimaryTypeDrawable = curPrimaryDrawable;
                }
                int latestRes = readTypeResId(pType);
                if (latestRes != 0) {
                    st.origPrimaryTypeResId = latestRes;
                }
            }

            int sub1 = getSubId(st.primaryView);
            int sub2 = getSubId(st.secondaryView);
            int dds = dataSim == null ? -1 : dataSim.id();
            int source = SbDataSim.matchingView(dds, sub1, sub2);
            boolean userAllowType = !hideType && source >= 0 && isCellularDataActive(container)
                    && (!dataSim.label().isEmpty() || dataSim.allowNativeFallback());

            if (!userAllowType) {
                // 手动隐藏开关开启、连接 Wi-Fi 或关闭移动数据：一律隐藏 #mobile_type 并清零临时挤压态
                st.squeezeHideType = false;
                st.squeezeFallbackMinAvailW = 0f;
                st.lastAvailW = Float.NaN;
                st.lastAllowType = false;
                if (pType.getVisibility() != View.GONE) {
                    inInternalAuxUpdate = true;
                    try {
                        pType.setVisibility(View.GONE);
                        changed = true;
                    } finally {
                        inInternalAuxUpdate = false;
                    }
                }
            } else {
                // 只有明确属于当前数据卡的资源可作为回退。主视图可能还挂着上一次的镜像。
                int pResId = st.origPrimaryTypeResId;
                Drawable pOwnDrawable = st.origPrimaryTypeDrawable;
                boolean primaryHasOwn = st.origPrimaryTypeVis == View.VISIBLE
                        && (pResId != 0 || pOwnDrawable != null);

                int sResId = readTypeResId(sType);
                Drawable sDrawable = sType != null ? sType.getDrawable() : null;
                boolean secondaryHasOwn = sType != null
                        && sType.getVisibility() == View.VISIBLE
                        && (sResId != 0 || sDrawable != null);

                boolean useSecondary = source == 1;
                boolean hasOwn = source == 0 ? primaryHasOwn : useSecondary && secondaryHasOwn;
                if (!hasOwn && dataSim.label().isEmpty()) {
                    st.squeezeHideType = false;
                    st.squeezeFallbackMinAvailW = 0f;
                    st.lastAvailW = Float.NaN;
                    st.lastAllowType = false;
                    if (pType.getVisibility() != View.GONE) {
                        inInternalAuxUpdate = true;
                        try {
                            pType.setVisibility(View.GONE);
                            changed = true;
                        } finally {
                            inInternalAuxUpdate = false;
                        }
                    }
                } else {
                    int activeResId = !hasOwn ? 0 : useSecondary ? sResId : pResId;
                    String label = SbDataSim.resolveLabel(dataSim.label(), resolveNetworkLabel(res, activeResId));
                    int typeMarginStart = signalRowW + Math.round(TYPE_GAP_DP * dp * typeScale / 100f);

                    NetworkTypeDrawable ntd = null;
                    int typeTargetW;
                    int typeTargetH;
                    boolean visualChanged = false;
                    if (label != null) {
                        ntd = st.networkTypeDrawable;
                        if (ntd == null) {
                            ntd = new NetworkTypeDrawable(dp);
                            st.networkTypeDrawable = ntd;
                        } else {
                            ntd.updateDensity(dp);
                        }
                        resolveTypeFont(container, resolvedFontScratch);
                        visualChanged = ntd.setLabel(label);
                        visualChanged |= ntd.setStyle(typeScale,
                                resolvedFontScratch.typeface,
                                resolvedFontScratch.variationSettings);
                        typeTargetW = ntd.getIntrinsicWidth();
                        typeTargetH = stackedH;
                    } else {
                        Drawable refDrawable = useSecondary
                                ? sDrawable : pOwnDrawable;
                        typeTargetH = Math.max(1, Math.round(StackedSignalDrawable.INK_HEIGHT_DP * dp));
                        int iw = refDrawable != null ? refDrawable.getIntrinsicWidth() : 0;
                        int ih = refDrawable != null ? refDrawable.getIntrinsicHeight() : 0;
                        typeTargetW = (iw > 0 && ih > 0)
                                ? Math.max(1, Math.round((float) typeTargetH * iw / ih))
                                : Math.round(14.0f * dp);
                    }

                    // 顶栏（mIsTopStatusBar）自动原子岛挤压检测；锁屏状态栏绝不触发临时隐藏
                    if (isTopBar(container)) {
                        updateSqueezeState(container, st, containerW, signalRowW, typeMarginStart, typeTargetW, dp);
                    } else {
                        st.squeezeHideType = false;
                        st.squeezeFallbackMinAvailW = 0f;
                        st.lastAvailW = Float.NaN;
                    }

                    boolean effectiveAllowType = !st.squeezeHideType;
                    st.lastAllowType = effectiveAllowType;

                    if (!effectiveAllowType) {
                        if (pType.getVisibility() != View.GONE) {
                            inInternalAuxUpdate = true;
                            try {
                                pType.setVisibility(View.GONE);
                                changed = true;
                            } finally {
                                inInternalAuxUpdate = false;
                            }
                        }
                    } else if (label != null) {
                        // 字体版随信号格居中，间距跟随制式缩放。
                        inInternalAuxUpdate = true;
                        try {
                            if (pType.getDrawable() != ntd) {
                                pType.setImageDrawable(ntd);
                                ColorStateList tint = pType.getImageTintList();
                                if (tint != null) {
                                    ntd.setTintList(tint);
                                }
                                ColorFilter cf = pType.getColorFilter();
                                if (cf != null) {
                                    ntd.setColorFilter(cf);
                                }
                                changed = true;
                            } else if (visualChanged) {
                                pType.invalidate();
                            }
                            if (pType.getVisibility() != View.VISIBLE) {
                                pType.setVisibility(View.VISIBLE);
                                changed = true;
                            }
                        } finally {
                            inInternalAuxUpdate = false;
                        }
                        st.typeDrawableReplaced = true;

                        if (pType.getScaleType() != ImageView.ScaleType.FIT_XY) {
                            pType.setScaleType(ImageView.ScaleType.FIT_XY);
                            changed = true;
                        }
                        changed |= applyTypeLayout(pType, typeTargetW, typeTargetH,
                                Gravity.START | Gravity.CENTER_VERTICAL, typeMarginStart);
                        typeShowing = true;
                        typeRightEdge = typeMarginStart + typeTargetW;
                    } else {
                        // 无法识别的资源（如卫星图标等）安全回退原 Drawable
                        if (useSecondary) {
                            if (sDrawable == null) {
                                st.mirroredTypeSource = null;
                                st.mirroredTypeClone = null;
                            }
                            if (sDrawable != null && (st.mirroredTypeSource != sDrawable || st.mirroredTypeClone == null)) {
                                st.mirroredTypeSource = sDrawable;
                                st.mirroredTypeClone = cloneDrawable(sDrawable, res);
                            }
                            inInternalAuxUpdate = true;
                            try {
                                if (pType.getDrawable() != st.mirroredTypeClone) {
                                    pType.setImageDrawable(st.mirroredTypeClone);
                                    changed = true;
                                }
                                if (st.mirroredTypeClone == null && pType.getVisibility() != View.GONE) {
                                    pType.setVisibility(View.GONE);
                                    changed = true;
                                }
                                if (pType.getDrawable() != null && pType.getVisibility() != View.VISIBLE) {
                                    pType.setVisibility(View.VISIBLE);
                                    changed = true;
                                }
                            } finally {
                                inInternalAuxUpdate = false;
                            }
                            st.typeDrawableReplaced = true;
                        } else {
                            if (st.typeDrawableReplaced) {
                                inInternalAuxUpdate = true;
                                try {
                                    if (st.origPrimaryTypeResId != 0) {
                                        pType.setImageResource(st.origPrimaryTypeResId);
                                    } else if (st.origPrimaryTypeDrawable != null) {
                                        pType.setImageDrawable(st.origPrimaryTypeDrawable);
                                    }
                                    changed = true;
                                } finally {
                                    inInternalAuxUpdate = false;
                                }
                                st.typeDrawableReplaced = false;
                            }
                            if (pType.getDrawable() != null && pType.getVisibility() != View.VISIBLE) {
                                inInternalAuxUpdate = true;
                                try {
                                    pType.setVisibility(View.VISIBLE);
                                    changed = true;
                                } finally {
                                    inInternalAuxUpdate = false;
                                }
                            }
                        }

                        Drawable fallbackDrawable = pType.getDrawable();
                        if (pType.getVisibility() == View.VISIBLE && fallbackDrawable != null) {
                            int targetH = Math.max(1, Math.round(StackedSignalDrawable.INK_HEIGHT_DP * dp));
                            int iw = fallbackDrawable.getIntrinsicWidth();
                            int ih = fallbackDrawable.getIntrinsicHeight();
                            int targetW = (iw > 0 && ih > 0)
                                    ? Math.max(1, Math.round((float) targetH * iw / ih))
                                    : Math.round(14.0f * dp);
                            if (pType.getScaleType() != ImageView.ScaleType.FIT_XY) {
                                pType.setScaleType(ImageView.ScaleType.FIT_XY);
                                changed = true;
                            }
                            changed |= applyTypeLayout(pType, targetW, targetH,
                                    Gravity.START | Gravity.CENTER_VERTICAL, typeMarginStart);
                            typeShowing = true;
                            typeRightEdge = typeMarginStart + targetW;
                        }
                    }
                }
            }
        }

        // 3. 若 #vivo_mobile_hd 可见，移至整体最右侧防重叠
        if (st.primaryHd != null && st.primaryHd.getVisibility() == View.VISIBLE) {
            int hdStart = typeRightEdge + Math.round((typeShowing ? 1.5f : 1.0f) * dp);
            changed |= applyFrameGravityAndMarginStart(st.primaryHd, Gravity.START | Gravity.CENTER_VERTICAL, hdStart);
        }

        return changed;
    }

    private boolean restoreContainer(ViewGroup container, ContainerState st, String reason) {
        return restoreSimple(st) | restoreClassic(container, st, reason);
    }

    private boolean restoreClassic(ViewGroup container, ContainerState st, String reason) {
        if (!st.active) {
            st.squeezeHideType = false;
            st.squeezeFallbackMinAvailW = 0f;
            st.lastAvailW = Float.NaN;
            if (st.secondaryView != null && hiddenIcons.remove(st.secondaryView)) {
                st.secondaryView = null;
                return true;
            }
            return false;
        }

        boolean changed = false;
        if (st.secondaryView != null) {
            changed |= hiddenIcons.remove(st.secondaryView);
        }

        // 先解除 #mobile_type 可见性拦截登记，再完整还原 #mobile_type 全部原状态
        if (st.primaryType != null) {
            trackedTypeViews.remove(st.primaryType);
        }
        if (st.secondaryType != null) {
            trackedTypeViews.remove(st.secondaryType);
        }
        hasTrackedTypeVis = !trackedTypeViews.isEmpty();

        // 还原被隐藏拦截的宿主与副卡上下数据箭头（#inout_container / #mobile_in / #mobile_out）
        changed |= restoreInoutView(st.primaryInoutContainer);
        changed |= restoreInoutView(st.primaryMobileIn);
        changed |= restoreInoutView(st.primaryMobileOut);
        changed |= restoreInoutView(st.secondaryInoutContainer);
        changed |= restoreInoutView(st.secondaryMobileIn);
        changed |= restoreInoutView(st.secondaryMobileOut);
        hasBlockedInout = !blockedInoutViews.isEmpty();

        // 还原被修改的辅助视图（Drawable / Visibility / 尺寸 / ScaleType / LayoutParams）
        changed |= restorePrimaryType(st);
        changed |= restoreMirroredRoaming(st);
        if (st.layoutSaved) {
            if (st.signalRow != null) {
                changed |= applyFrameGravityAndMarginStart(st.signalRow,
                        st.origSignalRowGravity, st.origSignalRowMarginStart);
            }
            if (st.primaryType != null) {
                if (st.origTypeScaleType != null && st.primaryType.getScaleType() != st.origTypeScaleType) {
                    st.primaryType.setScaleType(st.origTypeScaleType);
                    changed = true;
                }
                changed |= applyTypeLayout(st.primaryType, st.origTypeWidth, st.origTypeHeight,
                        st.origTypeGravity, st.origTypeMarginStart);
            }
            if (st.primaryHd != null) {
                changed |= applyFrameGravityAndMarginStart(st.primaryHd, st.origHdGravity, st.origHdMarginStart);
            }
        }

        // 还原宿主 VivoMobileSignal 原生等级与 Drawable
        if (st.primarySignal != null) {
            restoreNativeSignal(st.primarySignal, st.origSignalDrawable);
            changed = true;
        }

        st.active = false;
        st.layoutSaved = false;
        st.lastAllowType = false;
        st.squeezeHideType = false;
        st.squeezeFallbackMinAvailW = 0f;
        st.lastAvailW = Float.NaN;
        st.typeDrawableReplaced = false;
        st.origPrimaryTypeResId = 0;
        st.origPrimaryTypeDrawable = null;
        st.mirroredTypeSource = null;
        st.mirroredTypeClone = null;
        st.primaryView = null;
        st.secondaryView = null;
        st.primarySignal = null;
        st.secondarySignal = null;
        st.signalRow = null;
        st.primaryType = null;
        st.secondaryType = null;
        st.primaryHd = null;
        st.primaryRoaming = null;
        st.secondaryRoaming = null;
        st.primaryRoamingSpace = null;
        st.secondaryRoamingSpace = null;
        st.primaryInoutContainer = null;
        st.primaryMobileIn = null;
        st.primaryMobileOut = null;
        st.secondaryInoutContainer = null;
        st.secondaryMobileIn = null;
        st.secondaryMobileOut = null;
        st.origSignalDrawable = null;
        st.origTypeScaleType = null;

        Log.i(TAG, "sb signal stack: restored top=" + isTopBar(container)
                + " kg=" + isKeyguardBar(container) + " reason=" + reason);
        return changed;
    }

    private boolean restorePrimaryType(ContainerState st) {
        ImageView pType = st.primaryType;
        if (pType == null) return false;
        boolean changed = false;
        inInternalAuxUpdate = true;
        try {
            if (st.typeDrawableReplaced) {
                if (st.origPrimaryTypeResId != 0) {
                    pType.setImageResource(st.origPrimaryTypeResId);
                } else if (st.origPrimaryTypeDrawable != null
                        && !(st.origPrimaryTypeDrawable instanceof NetworkTypeDrawable)) {
                    pType.setImageDrawable(st.origPrimaryTypeDrawable);
                } else {
                    pType.setImageDrawable(null);
                }
                changed = true;
            }
            if (pType.getVisibility() != st.origPrimaryTypeVis) {
                if (st.origPrimaryTypeVis != View.VISIBLE || pType.getDrawable() != null) {
                    pType.setVisibility(st.origPrimaryTypeVis);
                    changed = true;
                }
            }
        } finally {
            inInternalAuxUpdate = false;
        }
        st.typeDrawableReplaced = false;
        st.mirroredTypeSource = null;
        st.mirroredTypeClone = null;
        st.origPrimaryTypeDrawable = null;
        return changed;
    }

    private boolean hideAndBlockInout(View v) {
        if (v == null) return false;
        if (!blockedInoutViews.containsKey(v)) {
            blockedInoutViews.put(v, new InoutRecord(v.getVisibility()));
            hasBlockedInout = true;
        }
        if (v.getVisibility() != View.GONE) {
            inInternalVisUpdate = true;
            try {
                v.setVisibility(View.GONE);
            } finally {
                inInternalVisUpdate = false;
            }
            return true;
        }
        return false;
    }

    private boolean restoreInoutView(View v) {
        if (v == null) return false;
        InoutRecord rec = blockedInoutViews.remove(v);
        if (rec == null) return false;
        if (v.getVisibility() != rec.origVisibility) {
            inInternalVisUpdate = true;
            try {
                v.setVisibility(rec.origVisibility);
            } finally {
                inInternalVisUpdate = false;
            }
            return true;
        }
        return false;
    }

    private boolean restoreMirroredRoaming(ContainerState st) {
        if (!st.roamingMirrored) return false;
        boolean changed = false;
        ImageView pRoam = st.primaryRoaming;
        if (pRoam != null && (st.mirroredRoamingClone == null || pRoam.getDrawable() == st.mirroredRoamingClone)) {
            inInternalAuxUpdate = true;
            try {
                if (st.mirroredRoamingClone != null) {
                    pRoam.setImageDrawable(st.origPrimaryRoamingDrawable);
                }
                if (pRoam.getVisibility() != st.origPrimaryRoamingVis) {
                    pRoam.setVisibility(st.origPrimaryRoamingVis);
                }
                if (st.primaryRoamingSpace != null && st.primaryRoamingSpace.getVisibility() != st.origPrimaryRoamingSpaceVis) {
                    st.primaryRoamingSpace.setVisibility(st.origPrimaryRoamingSpaceVis);
                }
                changed = true;
            } finally {
                inInternalAuxUpdate = false;
            }
        }
        st.roamingMirrored = false;
        st.mirroredRoamingSource = null;
        st.mirroredRoamingClone = null;
        st.origPrimaryRoamingDrawable = null;
        return changed;
    }

    private void restoreNativeSignal(ImageView signalView, Drawable fallbackDrawable) {
        try {
            resetAnimatedDrawableId(signalView);
            SignalRecord rec = signalRecords.get(signalView);
            int level;
            boolean isVirtual;
            if (rec != null && rec.recorded) {
                level = rec.level;
                isVirtual = rec.isVirtual;
            } else {
                level = readFieldInt(signalView, fDisplayLevel, readFieldInt(signalView, fTargetLevel, 0));
                isVirtual = readFieldBool(signalView, fIsVirtual);
            }
            inInternalSetLevel = true;
            try {
                mSetLevel.invoke(signalView, level, Boolean.FALSE, isVirtual);
            } finally {
                inInternalSetLevel = false;
            }
        } catch (Throwable t) {
            Log.w(TAG, "sb signal stack: restoreNativeSignal via setLevel failed", t);
            if (fallbackDrawable != null && !(fallbackDrawable instanceof StackedSignalDrawable)) {
                try {
                    resetAnimatedDrawableId(signalView);
                    signalView.setImageDrawable(fallbackDrawable);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ---------------- 工具方法 ----------------

    private boolean isTargetContainer(ViewGroup container) {
        return isTopBar(container) || isKeyguardBar(container);
    }

    private boolean isTopBar(ViewGroup container) {
        return readFieldBool(container, fIsTopStatusBar);
    }

    private boolean isKeyguardBar(ViewGroup container) {
        return readFieldBool(container, fIsKeyguardStatusBar);
    }

    private String getSlot(View v) {
        try {
            Object r = mGetSlot.invoke(v);
            return r instanceof String ? (String) r : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private boolean origIconVisible(View v) {
        boolean prev = bypassVisibleCheck;
        bypassVisibleCheck = true;
        try {
            return Boolean.TRUE.equals(mIsIconVisible.invoke(v));
        } catch (Throwable t) {
            return false;
        } finally {
            bypassVisibleCheck = prev;
        }
    }

    private boolean isIconBlocked(View v) {
        if (mIsIconBlocked == null) return false;
        try {
            return Boolean.TRUE.equals(mIsIconBlocked.invoke(v));
        } catch (Throwable t) {
            return false;
        }
    }

    private int getSubId(View mobileView) {
        if (mobileView == null) return -1;
        try {
            if (mGetSubId != null) {
                Object r = mGetSubId.invoke(mobileView);
                if (r instanceof Integer) return (Integer) r;
            }
            if (fSubId != null) {
                return fSubId.getInt(mobileView);
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static int safeSlotIndex(int subId) {
        if (subId < 0) return -1;
        try {
            return SubscriptionManager.getSlotIndex(subId);
        } catch (Throwable t) {
            return -1;
        }
    }


    private int readSignalLevel(ImageView signalView) {
        if (signalView == null) return 0;
        SignalRecord rec = signalRecords.get(signalView);
        if (rec != null && rec.recorded) {
            return rec.level;
        }
        int lv = readFieldInt(signalView, fDisplayLevel, Integer.MIN_VALUE);
        if (lv == Integer.MIN_VALUE) {
            lv = readFieldInt(signalView, fTargetLevel, 0);
        }
        return lv;
    }

    private void resetAnimatedDrawableId(ImageView iv) {
        if (fDrawableId == null || iv == null) return;
        try {
            fDrawableId.setInt(iv, 0);
        } catch (Throwable ignored) {
        }
    }

    private ViewGroup findOwningContainer(View v) {
        ViewParent p = v.getParent();
        for (int depth = 0; depth < 8 && p != null; depth++, p = p.getParent()) {
            if (clsSic.isInstance(p) && p instanceof ViewGroup) {
                return (ViewGroup) p;
            }
        }
        return null;
    }

    private void resolveIdsIfNeeded(View anchor) {
        if (idsResolved) return;
        Resources res = anchor.getResources();
        idMobileSignal = res.getIdentifier("mobile_signal", "id", SYSUI);
        idMobileType = res.getIdentifier("mobile_type", "id", SYSUI);
        idSimpleType = res.getIdentifier("vivo_simple_network_type_icon", "id", SYSUI);
        idRow1 = res.getIdentifier("vivo_stacked_mobile_row1", "id", SYSUI);
        idRow2 = res.getIdentifier("vivo_stacked_mobile_row2", "id", SYSUI);
        idMobileHd = res.getIdentifier("vivo_mobile_hd", "id", SYSUI);
        idMobileRoaming = res.getIdentifier("mobile_roaming", "id", SYSUI);
        idMobileRoamingSpace = res.getIdentifier("mobile_roaming_space", "id", SYSUI);
        idInoutContainer = res.getIdentifier("inout_container", "id", SYSUI);
        idMobileIn = res.getIdentifier("mobile_in", "id", SYSUI);
        idMobileOut = res.getIdentifier("mobile_out", "id", SYSUI);
        idStatusBarViewStateTag = res.getIdentifier("status_bar_view_state_tag", "id", SYSUI);
        idsResolved = idMobileSignal != 0;
    }

    // ---------------- 顶栏原子岛挤压：优先临时隐藏网络制式保留堆叠信号格 ----------------

    /**
     * 仅采信 MeasureSpec.EXACTLY（>0）的最终分配宽度；LinearLayout/RelativeLayout 多遍测量中的
     * AT_MOST 临时上限未扣除电池宽度（如多出 ~187px），必须返回 0 跳过挤压翻转，避免同帧高频振荡。
     */
    private static int resolveMeasureContainerWidth(int widthSpec) {
        if (View.MeasureSpec.getMode(widthSpec) == View.MeasureSpec.EXACTLY) {
            int size = View.MeasureSpec.getSize(widthSpec);
            if (size > 0) return size;
        }
        return 0;
    }

    /**
     * 按 StatusIconContainer.calculateIconTranslations 的精确 LTR 坐标系评估宿主可用宽度：
     * - 原子岛展开（mAtomIslandWidth > 0.5f）时按系统同源阈值
     *   ((mAtomIslandWidth - mCenterCutoutWidth) / 2 - (batteryTrigger ? mBatteryWidth : 0))
     *   + mIslandSafetyMargin + mAvoidTranslationX 计算左安全边界；
     * - 当完整宽度 [堆叠信号 + 制式] 放不下时立即置 squeezeHideType = true；
     * - 当空间恢复到 >= fullW + 4dp 回滞（原子岛完全收起时无需额外 4dp）且高于兜底记录时恢复显示制式。
     */
    private void updateSqueezeState(ViewGroup container, ContainerState st, int containerW,
            int signalRowW, int typeMarginStart, int typeTargetW, float dp) {
        if (containerW <= 0 || st.primaryView == null) return;

        int hdW = measureVisibleViewWidth(st.primaryHd);
        int hdExtraFull = hdW > 0 ? Math.round(1.5f * dp) + hdW : 0;
        int hdExtraCompact = hdW > 0 ? Math.round(1.0f * dp) + hdW : 0;
        int signalFrameFullW = typeMarginStart + typeTargetW + hdExtraFull;
        int signalFrameCompactW = signalRowW + hdExtraCompact;
        int deltaTypeW = Math.max(0, signalFrameFullW - signalFrameCompactW);

        int roamW = measureRoamingWidth(st);
        int viewPad = st.primaryView.getPaddingStart() + st.primaryView.getPaddingEnd();
        int estCompactViewW = viewPad + roamW + signalFrameCompactW;
        int estFullViewW = viewPad + roamW + signalFrameFullW;

        int fullViewW;
        int compactViewW;
        int curW = st.primaryView.getMeasuredWidth();
        if (curW <= 0) curW = st.primaryView.getWidth();
        if (curW > 0) {
            if (st.primaryType != null && st.primaryType.getVisibility() == View.VISIBLE) {
                ViewGroup.LayoutParams tlp = st.primaryType.getLayoutParams();
                int curTypeW = (tlp != null && tlp.width > 0) ? tlp.width : typeTargetW;
                fullViewW = Math.max(estFullViewW, curW - curTypeW + typeTargetW);
                compactViewW = Math.max(estCompactViewW, fullViewW - deltaTypeW);
            } else {
                compactViewW = Math.max(estCompactViewW, curW);
                fullViewW = Math.max(estFullViewW, compactViewW + deltaTypeW);
            }
        } else {
            fullViewW = estFullViewW;
            compactViewW = estCompactViewW;
        }

        // StatusIconContainer.calculateIconTranslations 计算项宽为 paddingStart + width + paddingEnd
        int sicFullW = viewPad + fullViewW;
        int sicCompactW = viewPad + compactViewW;

        float rightEdge = containerW - container.getPaddingEnd();
        int iconSpacing = readFieldInt(container, fIconSpacing, 0);
        for (int i = container.getChildCount() - 1; i >= 0; i--) {
            View child = container.getChildAt(i);
            if (child == st.primaryView) {
                break;
            }
            if (child == st.secondaryView) {
                continue;
            }
            if (isSiblingCountedBySic(container, child)) {
                rightEdge -= (readChildSicWidth(child) + iconSpacing);
            }
        }

        float leftLimit = Math.max(0f, container.getPaddingStart());
        float islandW = readFieldFloat(container, fAtomIslandWidth, 0f);
        boolean islandActive = islandW > 0.5f;
        float minAllowedX = leftLimit;
        if (islandActive) {
            int cutoutW = readCenterCutoutWidth(container);
            float avoidTx = readFieldFloat(container, fAvoidTranslationX, 0f);
            float safetyMargin = readFieldFloat(container, fIslandSafetyMargin, 0f);
            String triggerId = readFieldString(container, fTriggerId);
            boolean batteryTrigger = "battery_charging".equals(triggerId) || "battery_low".equals(triggerId);
            float batteryW = batteryTrigger ? readFieldFloat(container, fBatteryWidth, 0f) : 0f;
            float islandThreshold = (((islandW - cutoutW) / 2.0f) - batteryW) + safetyMargin + avoidTx;
            if (islandThreshold > minAllowedX) {
                minAllowedX = islandThreshold;
            }
        } else {
            st.squeezeFallbackMinAvailW = 0f;
        }

        float availW = rightEdge - minAllowedX;
        st.lastAvailW = availW;

        boolean prevSqueeze = st.squeezeHideType;
        if (!prevSqueeze) {
            if (availW < sicFullW + 1.0f) {
                st.squeezeHideType = true;
            }
        } else {
            float hystPx = islandActive ? (SQUEEZE_RECOVER_HYST_DP * dp) : 1.0f;
            float needW = Math.max(sicFullW, st.squeezeFallbackMinAvailW) + hystPx;
            if (availW >= needW) {
                st.squeezeHideType = false;
                st.squeezeFallbackMinAvailW = 0f;
            }
        }

        if (st.squeezeHideType != prevSqueeze) {
            Log.i(TAG, "sb signal stack: squeezeHideType=" + st.squeezeHideType
                    + " availW=" + Math.round(availW)
                    + " cw=" + containerW
                    + " fullW=" + sicFullW
                    + " compactW=" + sicCompactW
                    + " islandW=" + Math.round(islandW));
        }
    }

    private void hidePrimaryTypeForSqueeze(ViewGroup container, ContainerState st) {
        if (st.primaryType != null && st.primaryType.getVisibility() != View.GONE) {
            inInternalAuxUpdate = true;
            try {
                st.primaryType.setVisibility(View.GONE);
            } finally {
                inInternalAuxUpdate = false;
            }
        }
        if (st.primaryHd != null && st.primaryHd.getVisibility() == View.VISIBLE) {
            float dp = container.getResources().getDisplayMetrics().density;
            int signalRowW = st.stackedDrawable != null
                    ? st.stackedDrawable.getIntrinsicWidth()
                    : Math.round(StackedSignalDrawable.WIDTH_DP * dp);
            applyFrameGravityAndMarginStart(st.primaryHd,
                    Gravity.START | Gravity.CENTER_VERTICAL,
                    signalRowW + Math.round(1.0f * dp));
        }
    }

    private static void remeasureAndRelayoutPrimary(ViewGroup container, View primaryView) {
        int h = container.getHeight();
        if (h <= 0) h = container.getMeasuredHeight();
        int wSpec = View.MeasureSpec.makeMeasureSpec(
                Math.max(0, container.getWidth()), View.MeasureSpec.UNSPECIFIED);
        int hSpec = h > 0
                ? View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
                : View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        primaryView.measure(wSpec, hSpec);
        int mw = primaryView.getMeasuredWidth();
        int mh = primaryView.getMeasuredHeight();
        int top = h > 0 ? (int) (h / 2.0f - mh / 2.0f) : primaryView.getTop();
        primaryView.layout(0, top, mw, top + mh);
    }

    private Object getViewState(ViewGroup container, View child) {
        if (child == null) return null;
        if (idStatusBarViewStateTag != 0) {
            Object tag = child.getTag(idStatusBarViewStateTag);
            if (tag != null) return tag;
        }
        if (mGetViewState != null && container != null) {
            try {
                Object target = Modifier.isStatic(mGetViewState.getModifiers()) ? null : container;
                return mGetViewState.invoke(target, child);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private boolean isPrimaryHiddenBySystem(Object iconState) {
        if (iconState == null) return false;
        int visState = readFieldInt(iconState, fStateVisibleState, STATE_ICON);
        if (visState != STATE_ICON) return true;
        int islandAnim = readFieldInt(iconState, fStateIslandAnim, 0);
        return islandAnim == ISLAND_ANIM_DISAPPEAR;
    }

    private boolean isSiblingCountedBySic(ViewGroup container, View child) {
        if (child == null) return false;
        if (clsStatusIconDisplayable != null && !clsStatusIconDisplayable.isInstance(child)) {
            return false;
        }
        if (mDispIsIconVisible != null) {
            try {
                if (!Boolean.TRUE.equals(mDispIsIconVisible.invoke(child))) return false;
            } catch (Throwable ignored) {
                return false;
            }
        } else if (child.getVisibility() != View.VISIBLE) {
            return false;
        }
        if (mDispIsIconBlocked != null) {
            try {
                if (Boolean.TRUE.equals(mDispIsIconBlocked.invoke(child))) return false;
            } catch (Throwable ignored) {
            }
        }
        String slot = null;
        if (mDispGetSlot != null) {
            try {
                Object s = mDispGetSlot.invoke(child);
                if (s instanceof String) slot = (String) s;
            } catch (Throwable ignored) {
            }
        }
        if (slot != null) {
            if (isSlotIgnored(container, slot)) return false;
            if (mShouldShowByPolicy != null) {
                try {
                    if (!Boolean.TRUE.equals(mShouldShowByPolicy.invoke(container, slot))) return false;
                } catch (Throwable ignored) {
                }
            }
        }
        return true;
    }

    private boolean isSlotIgnored(ViewGroup container, String slot) {
        if (slot == null || fIgnoredSlots == null) return false;
        try {
            Object obj = fIgnoredSlots.get(container);
            return obj instanceof Collection<?> && ((Collection<?>) obj).contains(slot);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private int readChildSicWidth(View child) {
        int w = -1;
        if (clsStatusBarIconView != null && clsStatusBarIconView.isInstance(child) && mGetStaticIconWidth != null) {
            w = invokeInt(child, mGetStaticIconWidth, -1);
        }
        if (w < 0) {
            w = child.getWidth() > 0 ? child.getWidth() : child.getMeasuredWidth();
        }
        return child.getPaddingStart() + Math.max(0, w) + child.getPaddingEnd();
    }

    private static int measureVisibleViewWidth(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return 0;
        int w = v.getMeasuredWidth();
        if (w <= 0) w = v.getWidth();
        if (w <= 0 && v instanceof ImageView) {
            Drawable d = ((ImageView) v).getDrawable();
            if (d != null) w = Math.max(0, d.getIntrinsicWidth());
        }
        return Math.max(0, w);
    }

    private static int measureRoamingWidth(ContainerState st) {
        int roamW = measureVisibleViewWidth(st.primaryRoaming);
        int spaceW = measureVisibleViewWidth(st.primaryRoamingSpace);
        return Math.max(roamW, spaceW);
    }

    private int readCenterCutoutWidth(ViewGroup container) {
        if (fStatusIslandPolicy == null || fCenterCutoutWidth == null) return 0;
        try {
            Object policy = fStatusIslandPolicy.get(container);
            if (policy != null) {
                return fCenterCutoutWidth.getInt(policy);
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static float readFieldFloat(Object obj, Field f, float def) {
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

    private static String readFieldString(Object obj, Field f) {
        if (obj == null || f == null) return null;
        try {
            Object v = f.get(obj);
            return v instanceof String ? (String) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int invokeInt(Object obj, Method m, int def) {
        if (obj == null || m == null) return def;
        try {
            Object v = m.invoke(obj);
            if (v instanceof Number) return ((Number) v).intValue();
        } catch (Throwable ignored) {
        }
        return def;
    }

    private int readTypeResId(ImageView iv) {
        if (iv == null) return 0;
        Integer cached = typeResIds.get(iv);
        if (cached != null) return cached;
        int resId = readFieldInt(iv, fImageViewResource, 0);
        if (resId != 0) {
            typeResIds.put(iv, resId);
        }
        return resId;
    }

    /**
     * 通过 SparseArray 缓存 vivo / AOSP SystemUI 全部 mobiledata 资源 ID 到文本标签的映射，
     * 无法识别的资源（如卫星图标 ic_sat_mobiledata）缓存为未知哨兵并安全返回 null 回退原 Drawable。
     */
    private String resolveNetworkLabel(Resources res, int resId) {
        if (res == null || resId == 0) return null;
        String cached = typeLabelCache.get(resId);
        if (cached != null) {
            return cached.isEmpty() ? null : cached;
        }
        String label = null;
        try {
            String entry = res.getResourceEntryName(resId);
            label = NetworkType.label(entry);
        } catch (Throwable ignored) {
        }
        typeLabelCache.put(resId, label != null ? label : LABEL_UNKNOWN);
        return label;
    }

    enum NetworkType {
        NATIVE, HIDE, CUSTOM;

        static NetworkType forSimple(boolean dualRows, boolean hide, int scale, String font) {
            if (!dualRows) return NATIVE;
            if (hide) return HIDE;
            return scale == TYPE_SCALE_DEFAULT && FONT_SYS.equals(font) ? NATIVE : CUSTOM;
        }

        static String label(String entry) {
            if (entry == null || entry.isEmpty()) return null;
            String s = entry.toLowerCase(Locale.ROOT);
            if (!s.contains("mobiledata")) return null;
            if (s.startsWith("vivo_")) s = s.substring(5);
            if (s.startsWith("ic_")) s = s.substring(3);

            if (s.startsWith("5g_a_") || s.startsWith("5ga_")) return "5GA";
            if (s.startsWith("5g_plus_")) return "5G+";
            if (s.startsWith("5g_e_")) return "5GE";
            if (s.startsWith("5g_mobiledata")) return "5G";
            if (s.startsWith("4_5g_plus_")) return "4.5G+";
            if (s.startsWith("4_5g_")) return "4.5G";
            if (s.startsWith("4g_plus_") || s.startsWith("4g_lte_plus_")) return "4G+";
            if (s.startsWith("4g_mobiledata") || s.startsWith("4g_lte_mobiledata")) return "4G";
            if (s.startsWith("lte_plus_")) return "LTE+";
            if (s.startsWith("lte_mobiledata")) return "LTE";
            if (s.startsWith("3g_mobiledata")) return "3G";
            if (s.startsWith("2g_mobiledata")) return "2G";
            if (s.startsWith("h_plus_")) return "H+";
            if (s.startsWith("h_mobiledata")) return "H";
            if (s.startsWith("e_mobiledata")) return "E";
            if (s.startsWith("g_mobiledata")) return "G";
            if (s.startsWith("1x_mobiledata")) return "1X";
            return null;
        }
    }

    private static ImageView findImageView(View root, int id) {
        if (root == null || id == 0) return null;
        View v = root.findViewById(id);
        return v instanceof ImageView ? (ImageView) v : null;
    }

    private static Drawable cloneDrawable(Drawable src, Resources res) {
        if (src == null) return null;
        Drawable.ConstantState cs = src.getConstantState();
        if (cs != null) {
            try {
                return cs.newDrawable(res).mutate();
            } catch (Throwable ignored) {
            }
        }
        return src;
    }

    private static boolean applyMarginStart(View v, int marginStart) {
        if (v == null) return false;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (!(lp instanceof ViewGroup.MarginLayoutParams)) return false;
        ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
        if (mlp.getMarginStart() == marginStart) return false;
        mlp.setMarginStart(marginStart);
        v.setLayoutParams(mlp);
        return true;
    }

    private static boolean applyFrameGravityAndMarginStart(View v, int gravity, int marginStart) {
        if (v == null) return false;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (!(lp instanceof FrameLayout.LayoutParams)) {
            return applyMarginStart(v, marginStart);
        }
        FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
        if (flp.gravity == gravity && flp.getMarginStart() == marginStart) return false;
        flp.gravity = gravity;
        flp.setMarginStart(marginStart);
        v.setLayoutParams(flp);
        return true;
    }

    private static boolean applyTypeLayout(View v, int width, int height, int gravity, int marginStart) {
        if (v == null) return false;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp == null) return false;
        if (lp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
            if (flp.width == width && flp.height == height
                    && flp.gravity == gravity && flp.getMarginStart() == marginStart) {
                return false;
            }
            flp.width = width;
            flp.height = height;
            flp.gravity = gravity;
            flp.setMarginStart(marginStart);
            v.setLayoutParams(flp);
            return true;
        }
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            if (mlp.width == width && mlp.height == height && mlp.getMarginStart() == marginStart) {
                return false;
            }
            mlp.width = width;
            mlp.height = height;
            mlp.setMarginStart(marginStart);
            v.setLayoutParams(mlp);
            return true;
        }
        if (lp.width == width && lp.height == height) return false;
        lp.width = width;
        lp.height = height;
        v.setLayoutParams(lp);
        return true;
    }

    private static boolean readFieldBool(Object obj, Field f) {
        if (obj == null || f == null) return false;
        try {
            return f.getBoolean(obj);
        } catch (Throwable t) {
            return false;
        }
    }

    private static int readFieldInt(Object obj, Field f, int def) {
        if (obj == null || f == null) return def;
        try {
            return f.getInt(obj);
        } catch (Throwable t) {
            return def;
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

    // ---------------- 状态对象 ----------------

    private static final class ResolvedFont {
        Typeface typeface = NetworkTypeDrawable.DEFAULT_TYPEFACE;
        String variationSettings;
    }

    private static final class SignalRecord {
        int level;
        boolean isVirtual;
        boolean recorded;
    }

    private static final class InoutRecord {
        int origVisibility;

        InoutRecord(int origVisibility) {
            this.origVisibility = origVisibility;
        }
    }

    private static final class TypeViewBinding {
        final WeakReference<ViewGroup> containerRef;
        final ContainerState state;
        final boolean isPrimary;

        TypeViewBinding(ViewGroup container, ContainerState state, boolean isPrimary) {
            this.containerRef = new WeakReference<>(container);
            this.state = state;
            this.isPrimary = isPrimary;
        }
    }

    private static final class ContainerState {
        View simpleSlot;
        ImageView simpleImage;
        Drawable simpleOriginal;
        int simpleOriginalResId;
        boolean active;
        boolean syncPending;
        boolean relayoutPending;
        boolean layoutSaved;
        boolean lastAllowType;
        boolean squeezeHideType;
        float squeezeFallbackMinAvailW;
        float lastAvailW = Float.NaN;

        View primaryView;
        View secondaryView;
        ImageView primarySignal;
        ImageView secondarySignal;
        View signalRow;
        ImageView primaryType;
        ImageView secondaryType;
        ImageView primaryHd;
        ImageView primaryRoaming;
        ImageView secondaryRoaming;
        View primaryRoamingSpace;
        View secondaryRoamingSpace;
        View primaryInoutContainer;
        View primaryMobileIn;
        View primaryMobileOut;
        View secondaryInoutContainer;
        View secondaryMobileIn;
        View secondaryMobileOut;

        StackedSignalDrawable stackedDrawable;
        NetworkTypeDrawable networkTypeDrawable;
        Drawable origSignalDrawable;
        int origSignalRowMarginStart;
        int origSignalRowGravity;
        int origTypeWidth;
        int origTypeHeight;
        int origTypeGravity;
        int origTypeMarginStart;
        ImageView.ScaleType origTypeScaleType;
        int origHdGravity;
        int origHdMarginStart;

        boolean typeDrawableReplaced;
        int origPrimaryTypeVis;
        int origPrimaryTypeResId;
        Drawable origPrimaryTypeDrawable;
        Drawable mirroredTypeSource;
        Drawable mirroredTypeClone;

        boolean roamingMirrored;
        int origPrimaryRoamingVis;
        int origPrimaryRoamingSpaceVis;
        Drawable origPrimaryRoamingDrawable;
        Drawable mirroredRoamingSource;
        Drawable mirroredRoamingClone;
    }

    // ---------------- OriginOS 7 双卡堆叠信号 Drawable ----------------

    /**
     * 严格对齐 OriginOS 7 原生 vivo_signal_strength_4.xml 水平几何（14.8dp × 12.0dp）：
     * - 4 列 x = 1.0 / 4.7 / 8.4 / 12.1 dp，柱宽 2.2dp，圆角 0.8dp；
     * - 上排（卡 1）：4 根递增圆角竖条，bottom = 8.0dp，高 2.8 / 4.1 / 5.5 / 7.2 dp（第 4 格顶 = 0.8dp）；
     * - 中缝：1.4dp（8.0 ~ 9.4 dp）；
     * - 下排（卡 2）：4 颗等高圆角胶囊条，y = 9.4 ~ 11.8 dp（高 2.4dp，圆角 0.8dp，底 = 11.8dp）；
     * - 亮格 0xFFFFFFFF（alpha=255），暗格 0x33FFFFFF（alpha=51），完整支持 setTintList / setColorFilter 自动跟随深浅色。
     */
    static final class StackedSignalDrawable extends Drawable {
        static final float WIDTH_DP = 14.8f;
        static final float HEIGHT_DP = 12.0f;
        static final float INK_TOP_DP = 0.8f;
        static final float INK_BOTTOM_DP = 11.8f;
        static final float INK_HEIGHT_DP = INK_BOTTOM_DP - INK_TOP_DP;

        private static final float[] BAR_X = {1.0f, 4.7f, 8.4f, 12.1f};
        private static final float BAR_W = 2.2f;
        private static final float RADIUS = 0.8f;

        private static final float TOP_BOTTOM = 8.0f;
        private static final float[] TOP_Y = {
                TOP_BOTTOM - 2.8f,
                TOP_BOTTOM - 4.1f,
                TOP_BOTTOM - 5.5f,
                TOP_BOTTOM - 7.2f,
        };
        private static final float BOT_TOP = 9.4f;
        private static final float BOT_BOTTOM = 11.8f;

        private static final int DIM_ALPHA = 51; // 0x33 (0.2 * 255)

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        private float density;
        private int intrinsicW;
        private int intrinsicH;
        private int level1;
        private int level2;
        private int alpha = 255;

        private ColorFilter userFilter;
        private ColorStateList tintList;
        private BlendMode tintBlendMode = BlendMode.SRC_IN;
        private ColorFilter tintFilter;
        private int lastTintColor;
        private BlendMode lastTintMode;
        private boolean hasTintFilter;

        StackedSignalDrawable(float density) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFFFFFFFF);
            updateDensity(density);
        }

        void updateDensity(float d) {
            float valid = d > 0f ? d : 3.5f;
            if (Float.compare(density, valid) == 0) return;
            density = valid;
            intrinsicW = Math.round(WIDTH_DP * valid);
            intrinsicH = Math.round(HEIGHT_DP * valid);
        }

        boolean setLevels(int sim1Level, int sim2Level) {
            int l1 = SbDataSim.level(sim1Level);
            int l2 = SbDataSim.level(sim2Level);
            if (l1 == level1 && l2 == level2) return false;
            level1 = l1;
            level2 = l2;
            invalidateSelf();
            return true;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            float left = b.left;
            float top = b.top;
            float sx = b.width() / WIDTH_DP;
            float sy = b.height() / HEIGHT_DP;
            float rx = RADIUS * sx;
            float ry = RADIUS * sy;

            int brightA = alpha;
            int dimA = (alpha * DIM_ALPHA + 127) / 255;

            paint.setColor(0xFFFFFFFF);

            // 上排：卡 1 递增圆角竖条
            for (int i = 0; i < 4; i++) {
                paint.setAlpha(i < level1 ? brightA : dimA);
                float x = left + BAR_X[i] * sx;
                rect.set(x, top + TOP_Y[i] * sy, x + BAR_W * sx, top + TOP_BOTTOM * sy);
                canvas.drawRoundRect(rect, rx, ry, paint);
            }

            // 下排：卡 2 等高圆角胶囊条
            float botTop = top + BOT_TOP * sy;
            float botBottom = top + BOT_BOTTOM * sy;
            for (int i = 0; i < 4; i++) {
                paint.setAlpha(i < level2 ? brightA : dimA);
                float x = left + BAR_X[i] * sx;
                rect.set(x, botTop, x + BAR_W * sx, botBottom);
                canvas.drawRoundRect(rect, rx, ry, paint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            int clamped = Math.max(0, Math.min(255, alpha));
            if (this.alpha != clamped) {
                this.alpha = clamped;
                invalidateSelf();
            }
        }

        @Override
        public int getAlpha() {
            return alpha;
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            userFilter = colorFilter;
            applyFilter();
            invalidateSelf();
        }

        @Override
        public ColorFilter getColorFilter() {
            return userFilter;
        }

        @Override
        public void setTintList(ColorStateList tint) {
            tintList = tint;
            updateTintFilter();
            invalidateSelf();
        }

        @Override
        public void setTintBlendMode(BlendMode blendMode) {
            tintBlendMode = blendMode != null ? blendMode : BlendMode.SRC_IN;
            updateTintFilter();
            invalidateSelf();
        }

        @Override
        public boolean isStateful() {
            return (tintList != null && tintList.isStateful()) || super.isStateful();
        }

        @Override
        protected boolean onStateChange(int[] state) {
            if (tintList != null && updateTintFilter()) {
                invalidateSelf();
                return true;
            }
            return false;
        }

        private boolean updateTintFilter() {
            if (tintList == null) {
                boolean had = hasTintFilter;
                tintFilter = null;
                hasTintFilter = false;
                applyFilter();
                return had;
            }
            int color = tintList.getColorForState(getState(), tintList.getDefaultColor());
            BlendMode mode = tintBlendMode != null ? tintBlendMode : BlendMode.SRC_IN;
            if (!hasTintFilter || color != lastTintColor || mode != lastTintMode) {
                lastTintColor = color;
                lastTintMode = mode;
                tintFilter = new BlendModeColorFilter(color, mode);
                hasTintFilter = true;
                applyFilter();
                return true;
            }
            applyFilter();
            return false;
        }

        private void applyFilter() {
            paint.setColorFilter(userFilter != null ? userFilter : tintFilter);
        }

        @Override
        public int getIntrinsicWidth() {
            return intrinsicW;
        }

        @Override
        public int getIntrinsicHeight() {
            return intrinsicH;
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    // ---------------- 字体版网络制式 Drawable ----------------

    /**
     * 字体版网络制式标（5G / 5GA / 5GE / 5G+ / 4G / 4G+ / 4.5G / LTE / 3G / 2G / H+ / H / E / G / 1X）：
     * - 支持系统默认（无衬线字重 540）、跟随锁屏字体及 /system/fonts 下的自定义字体；
     * - 100% 基准光学墨迹净高 9.0dp（80%=7.2dp ~ 120%=10.8dp），在 12.0dp 同高框内零裁切；
     * - 使用复用 Path + RectF 的 Paint.getTextPath + computeBounds(rectF, true) 实测精确浮点墨迹边界，
     *   将主字形墨迹垂直中点严格锚定在堆叠信号格光学中点 midY = (0.8dp + 11.8dp) / 2 = 6.3dp，
     *   保证 80%~120% 全档居中平行误差 <= 0.5px 且 draw() 零每帧堆分配；
     * - 对 5GA / 5GE：主部（5G）与后缀（A/E）独立两轮收敛求解字号，使后缀浮点墨迹净高精确为 2/3 主部净高并紧凑齐底；
     * - 对 5G+ / 4G+ / 4.5G+ / H+ / LTE+：后缀 + 按 0.60× 主部净高紧贴主部顶边精排；
     * - 完整转发 setTintList / setColorFilter 自动跟随状态栏深浅色。
     */
    static final class NetworkTypeDrawable extends Drawable {
        private static final float HEIGHT_DP = StackedSignalDrawable.HEIGHT_DP;
        private static final float SIGNAL_INK_MID_DP =
                (StackedSignalDrawable.INK_TOP_DP + StackedSignalDrawable.INK_BOTTOM_DP) * 0.5f; // 6.3dp
        private static final float BASE_INK_HEIGHT_DP = 9.0f;
        private static final float SUFFIX_BOTTOM_RATIO = 2f / 3f;
        private static final float SUFFIX_PLUS_RATIO = 0.60f;
        private static final float SUFFIX_BOTTOM_GAP_RATIO = 0.06f;
        private static final float SUFFIX_PLUS_GAP_RATIO = 0.05f;

        private static final int DEFAULT_FONT_WEIGHT = 540;
        private static final float LETTER_SPACING = -0.02f;
        private static final float HORIZ_PAD_DP = 0.25f;

        private static final int SUFFIX_NONE = 0;
        private static final int SUFFIX_BOTTOM = 1; // 5GA / 5GE：后缀 2/3 净高齐底
        private static final int SUFFIX_TOP = 2;    // 5G+ / 4G+ / H+ / LTE+：+ 0.60× 净高齐顶

        static final Typeface DEFAULT_TYPEFACE = createDefaultTypeface();

        private static Typeface createDefaultTypeface() {
            try {
                return Typeface.create(Typeface.SANS_SERIF, DEFAULT_FONT_WEIGHT, false);
            } catch (Throwable t) {
                return Typeface.SANS_SERIF;
            }
        }

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Path measurePath = new Path();
        private final Rect fallbackRect = new Rect();
        private final RectF mainBounds = new RectF();
        private final RectF suffixBounds = new RectF();

        private String label = "";
        private String mainPart = "";
        private String suffixPart = "";
        private int suffixMode = SUFFIX_NONE;
        private int scalePct = TYPE_SCALE_DEFAULT;
        private Typeface typeface = DEFAULT_TYPEFACE;
        private String fontVariationSettings;

        private float density;
        private int intrinsicW = 1;
        private int intrinsicH = 1;
        private int alpha = 255;

        private String cachedMeasureLabel;
        private float cachedMeasureBoxH = -1f;
        private int cachedMeasureScale = -1;
        private Typeface cachedMeasureTypeface;
        private String cachedMeasureFontVar;

        private float cachedMainTextSize;
        private float cachedMainLeft;
        private float cachedMainTop;
        private float cachedMainBottom;
        private float cachedMainWidth = 1f;

        private float cachedSuffixTextSize;
        private float cachedSuffixLeft;
        private float cachedSuffixTop;
        private float cachedSuffixBottom;
        private float cachedSuffixGap;
        private float cachedTotalInkWidth = 1f;

        private ColorFilter userFilter;
        private ColorStateList tintList;
        private BlendMode tintBlendMode = BlendMode.SRC_IN;
        private ColorFilter tintFilter;
        private int lastTintColor;
        private BlendMode lastTintMode;
        private boolean hasTintFilter;

        NetworkTypeDrawable(float density) {
            paint.setTypeface(DEFAULT_TYPEFACE);
            paint.setLetterSpacing(LETTER_SPACING);
            paint.setStyle(Paint.Style.FILL);
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setColor(0xFFFFFFFF);
            updateDensity(density);
        }

        void updateDensity(float d) {
            float valid = d > 0f ? d : 3.5f;
            if (Float.compare(density, valid) == 0) return;
            density = valid;
            cachedMeasureBoxH = -1f;
            recomputeIntrinsics();
        }

        boolean setLabel(String nextLabel) {
            String normalized = nextLabel != null ? nextLabel : "";
            if (label.equals(normalized)) return false;
            label = normalized;
            splitLabel(normalized);
            cachedMeasureLabel = null;
            recomputeIntrinsics();
            invalidateSelf();
            return true;
        }

        boolean setStyle(int nextScalePct, Typeface nextTypeface, String nextFontVar) {
            int clampedScale = Math.max(TYPE_SCALE_MIN, Math.min(TYPE_SCALE_MAX, nextScalePct));
            Typeface resolvedTf = nextTypeface != null ? nextTypeface : DEFAULT_TYPEFACE;
            boolean sameScale = clampedScale == scalePct;
            boolean sameTf = Objects.equals(typeface, resolvedTf);
            boolean sameVar = Objects.equals(fontVariationSettings, nextFontVar);
            if (sameScale && sameTf && sameVar) return false;

            scalePct = clampedScale;
            typeface = resolvedTf;
            fontVariationSettings = nextFontVar;
            paint.setTypeface(resolvedTf);
            try {
                paint.setFontVariationSettings(nextFontVar);
            } catch (Throwable ignored) {
            }
            cachedMeasureLabel = null;
            recomputeIntrinsics();
            invalidateSelf();
            return true;
        }

        private void splitLabel(String text) {
            if ("5GA".equals(text) || "5GE".equals(text)) {
                mainPart = text.substring(0, 2);
                suffixPart = text.substring(2);
                suffixMode = SUFFIX_BOTTOM;
            } else if (text.length() > 1 && text.charAt(text.length() - 1) == '+') {
                mainPart = text.substring(0, text.length() - 1);
                suffixPart = "+";
                suffixMode = SUFFIX_TOP;
            } else {
                mainPart = text;
                suffixPart = "";
                suffixMode = SUFFIX_NONE;
            }
        }

        private void recomputeIntrinsics() {
            intrinsicH = Math.max(1, Math.round(HEIGHT_DP * density));
            if (label.isEmpty()) {
                intrinsicW = 1;
                return;
            }
            ensureMeasured(intrinsicH);
            int padPx = Math.max(1, Math.round(HORIZ_PAD_DP * density));
            intrinsicW = Math.max(1, (int) Math.ceil(cachedTotalInkWidth) + padPx * 2);
        }

        @SuppressWarnings("deprecation")
        private boolean measureInkBounds(String text, float textSize, RectF out) {
            paint.setTextSize(textSize);
            measurePath.rewind();
            paint.getTextPath(text, 0, text.length(), 0f, 0f, measurePath);
            measurePath.computeBounds(out, true);
            if (out.isEmpty() || out.height() <= 0.01f || out.width() <= 0.01f) {
                paint.getTextBounds(text, 0, text.length(), fallbackRect);
                out.set(fallbackRect);
            }
            return out.height() > 0.01f && out.width() > 0.01f;
        }

        private float solveTextSize(String text, float targetInkH, RectF outBounds) {
            float size = Math.max(1f, targetInkH * 1.4f);
            if (measureInkBounds(text, size, outBounds)) {
                float h = outBounds.height();
                if (h > 0.01f) {
                    size = size * (targetInkH / h);
                    if (measureInkBounds(text, size, outBounds)) {
                        h = outBounds.height();
                        if (h > 0.01f && Math.abs(h - targetInkH) > 0.05f) {
                            size = size * (targetInkH / h);
                            measureInkBounds(text, size, outBounds);
                        }
                    }
                }
            }
            return size;
        }

        private void ensureMeasured(float boxHeightPx) {
            if (label.isEmpty() || boxHeightPx <= 0f) return;
            if (label.equals(cachedMeasureLabel)
                    && Math.abs(boxHeightPx - cachedMeasureBoxH) < 0.01f
                    && scalePct == cachedMeasureScale
                    && Objects.equals(typeface, cachedMeasureTypeface)
                    && Objects.equals(fontVariationSettings, cachedMeasureFontVar)) {
                return;
            }
            float sy = boxHeightPx / HEIGHT_DP;
            float targetMainInkH = BASE_INK_HEIGHT_DP * (scalePct / 100f) * sy;

            float mainSize = solveTextSize(mainPart, targetMainInkH, mainBounds);
            float mainInkH = mainBounds.height() > 0.01f ? mainBounds.height() : targetMainInkH;
            float mainInkW = Math.max(1f, mainBounds.width());

            cachedMainTextSize = mainSize;
            cachedMainLeft = mainBounds.left;
            cachedMainTop = mainBounds.top;
            cachedMainBottom = mainBounds.bottom;
            cachedMainWidth = mainInkW;

            if (suffixMode != SUFFIX_NONE && !suffixPart.isEmpty()) {
                float suffixRatio = suffixMode == SUFFIX_BOTTOM ? SUFFIX_BOTTOM_RATIO : SUFFIX_PLUS_RATIO;
                float gapRatio = suffixMode == SUFFIX_BOTTOM ? SUFFIX_BOTTOM_GAP_RATIO : SUFFIX_PLUS_GAP_RATIO;
                float targetSuffixInkH = mainInkH * suffixRatio;
                float suffixSize = solveTextSize(suffixPart, targetSuffixInkH, suffixBounds);
                float suffixW = Math.max(1f, suffixBounds.width());
                float gap = Math.max(0.5f, mainInkH * gapRatio);

                cachedSuffixTextSize = suffixSize;
                cachedSuffixLeft = suffixBounds.left;
                cachedSuffixTop = suffixBounds.top;
                cachedSuffixBottom = suffixBounds.bottom;
                cachedSuffixGap = gap;
                cachedTotalInkWidth = mainInkW + gap + suffixW;
            } else {
                cachedSuffixTextSize = 0f;
                cachedSuffixLeft = 0f;
                cachedSuffixTop = 0f;
                cachedSuffixBottom = 0f;
                cachedSuffixGap = 0f;
                cachedTotalInkWidth = mainInkW;
            }

            cachedMeasureLabel = label;
            cachedMeasureBoxH = boxHeightPx;
            cachedMeasureScale = scalePct;
            cachedMeasureTypeface = typeface;
            cachedMeasureFontVar = fontVariationSettings;
        }

        @Override
        public void draw(Canvas canvas) {
            if (label.isEmpty()) return;
            Rect b = getBounds();
            if (b.isEmpty()) return;

            float boxH = b.height();
            ensureMeasured(boxH);
            paint.setColor(0xFFFFFFFF);
            paint.setAlpha(alpha);

            float sy = boxH / HEIGHT_DP;
            float midY = b.top + SIGNAL_INK_MID_DP * sy;
            float mainBaselineY = midY - (cachedMainTop + cachedMainBottom) * 0.5f;
            float startX = b.left + (b.width() - cachedTotalInkWidth) * 0.5f;

            paint.setTextSize(cachedMainTextSize);
            canvas.drawText(mainPart, startX - cachedMainLeft, mainBaselineY, paint);

            if (suffixMode != SUFFIX_NONE && !suffixPart.isEmpty()) {
                float suffixBaselineY = suffixMode == SUFFIX_BOTTOM
                        ? (mainBaselineY + cachedMainBottom - cachedSuffixBottom)
                        : (mainBaselineY + cachedMainTop - cachedSuffixTop);
                float suffixX = startX + cachedMainWidth + cachedSuffixGap - cachedSuffixLeft;
                paint.setTextSize(cachedSuffixTextSize);
                canvas.drawText(suffixPart, suffixX, suffixBaselineY, paint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            int clamped = Math.max(0, Math.min(255, alpha));
            if (this.alpha != clamped) {
                this.alpha = clamped;
                invalidateSelf();
            }
        }

        @Override
        public int getAlpha() {
            return alpha;
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            userFilter = colorFilter;
            applyFilter();
            invalidateSelf();
        }

        @Override
        public ColorFilter getColorFilter() {
            return userFilter;
        }

        @Override
        public void setTintList(ColorStateList tint) {
            tintList = tint;
            updateTintFilter();
            invalidateSelf();
        }

        @Override
        public void setTintBlendMode(BlendMode blendMode) {
            tintBlendMode = blendMode != null ? blendMode : BlendMode.SRC_IN;
            updateTintFilter();
            invalidateSelf();
        }

        @Override
        public boolean isStateful() {
            return (tintList != null && tintList.isStateful()) || super.isStateful();
        }

        @Override
        protected boolean onStateChange(int[] state) {
            if (tintList != null && updateTintFilter()) {
                invalidateSelf();
                return true;
            }
            return false;
        }

        private boolean updateTintFilter() {
            if (tintList == null) {
                boolean had = hasTintFilter;
                tintFilter = null;
                hasTintFilter = false;
                applyFilter();
                return had;
            }
            int color = tintList.getColorForState(getState(), tintList.getDefaultColor());
            BlendMode mode = tintBlendMode != null ? tintBlendMode : BlendMode.SRC_IN;
            if (!hasTintFilter || color != lastTintColor || mode != lastTintMode) {
                lastTintColor = color;
                lastTintMode = mode;
                tintFilter = new BlendModeColorFilter(color, mode);
                hasTintFilter = true;
                applyFilter();
                return true;
            }
            applyFilter();
            return false;
        }

        private void applyFilter() {
            paint.setColorFilter(userFilter != null ? userFilter : tintFilter);
        }

        @Override
        public int getIntrinsicWidth() {
            return intrinsicW;
        }

        @Override
        public int getIntrinsicHeight() {
            return intrinsicH;
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
