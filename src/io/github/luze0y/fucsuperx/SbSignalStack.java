package io.github.luze0y.fucsuperx;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.BlendMode;
import android.graphics.BlendModeColorFilter;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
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
 * - 网络制式标（5G/5GA/4G 等，优先取默认数据卡）仅在当前实际使用移动数据网络（非 Wi-Fi 且移动数据开启）时显示：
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

    private static final String TAG = "FucSuperX";
    private static final String SYSUI = "com.android.systemui";
    private static final String SIC = "com.android.systemui.statusbar.phone.StatusIconContainer";
    private static final String MODERN_VIEW = "com.android.systemui.statusbar.pipeline.shared.ui.view.ModernStatusBarView";
    private static final String MOBILE_VIEW = "com.android.systemui.statusbar.pipeline.mobile.ui.view.ModernStatusBarMobileView";
    private static final String VIVO_SIGNAL = "com.vivo.systemui.statusbar.network.VivoMobileSignal";
    private static final String ANIM_IV = "com.android.systemui.statusbar.AnimatedImageView";
    private static final String SLOT_MOBILE = "mobile";
    private static final String SLOT_WIFI = "wifi";

    /** 未知/非制式资源 ID 的负缓存哨兵值（避免重复查资源表）。 */
    private static final String LABEL_UNKNOWN = "";
    /** 信号框右侧到制式图标的布局间距（dp）：叠加信号框内 0.5dp 右余白，视觉间距约 2.5~2.7dp。 */
    private static final float TYPE_GAP_DP = 2.0f;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Thread MAIN_THREAD = Looper.getMainLooper().getThread();

    private final XposedModule module;
    private volatile boolean enabled;

    // 反射缓存
    private Class<?> clsSic;
    private Class<?> clsModernView;
    private Class<?> clsMobileView;
    private Field fIsTopStatusBar;
    private Field fIsKeyguardStatusBar;
    private Field fIgnoredSlots;
    private Field fSubId;
    private Field fDisplayLevel;
    private Field fTargetLevel;
    private Field fIsVirtual;
    private Field fDrawableId;
    private Field fImageViewResource;
    private Method mGetSlot;
    private Method mIsIconVisible;
    private Method mIsIconBlocked;
    private Method mGetSubId;
    private Method mSetLevel;

    // 资源 ID 缓存（首次定位容器时解析一次）
    private int idMobileSignal;
    private int idMobileType;
    private int idMobileHd;
    private int idMobileRoaming;
    private int idMobileRoamingSpace;
    private int idInoutContainer;
    private int idMobileIn;
    private int idMobileOut;
    private boolean idsResolved;

    // 跟踪状态（均由主线程维护；hiddenSecondary 同步化以防任意跨线程只读访问）
    private final WeakHashMap<ViewGroup, ContainerState> containers = new WeakHashMap<>();
    private final Set<View> hiddenSecondary = Collections.synchronizedSet(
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

    // 默认网络监听（判断当前是否实际走移动数据网络）
    private ConnectivityManager connMgr;
    private TelephonyManager baseTm;
    private TelephonyManager cachedSubTm;
    private int cachedSubTmId = Integer.MIN_VALUE;
    private boolean netMonitorTried;
    private boolean netMonitorRegistered;
    private Network defaultNetwork;
    private volatile boolean cellularDefaultNet;
    private ConnectivityManager.NetworkCallback netCallback;

    // 重入守卫（主线程）
    private boolean bypassVisibleCheck;
    private boolean inInternalSetLevel;
    private boolean inInternalAuxUpdate;
    private boolean inInternalVisUpdate;

    SbSignalStack(XposedModule module) {
        this.module = module;
    }

    void install(ClassLoader cl) throws Throwable {
        load();
        Conf.subscribe(k -> {
            if ("sb_signal_stack".equals(k)
                    || "sb_capsule".equals(k)
                    || "sb_capsule_keyguard".equals(k)
                    || "sb_capsule_tint".equals(k)) {
                MAIN.post(() -> {
                    load();
                    Log.i(TAG, "sb signal stack: conf key=" + k + " enabled=" + enabled);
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

        mGetSlot = findMethod(clsModernView, "getSlot");
        mIsIconVisible = findMethod(clsModernView, "isIconVisible");
        mIsIconBlocked = findMethod(clsModernView, "isIconBlocked");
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
                    syncContainer(container);
                } catch (Throwable t) {
                    Log.w(TAG, "sb signal stack: onMeasure pre-sync failed", t);
                }
            }
            Object result = chain.proceed();
            if (target) {
                try {
                    // 兼容 SbCapsule.onMeasure 位于内层 hook 时在 chain.proceed() 中补回 "mobile" 忽略槽位
                    ContainerState st = containers.get(container);
                    if (st != null && st.active && isMobileIgnored(container)) {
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
                if (self instanceof ViewGroup) {
                    ViewGroup container = (ViewGroup) self;
                    if (isTargetContainer(container)) {
                        try {
                            syncContainer(container);
                        } catch (Throwable t) {
                            Log.w(TAG, "sb signal stack: calculateIconTranslations sync failed", t);
                        }
                    }
                }
                return chain.proceed();
            });
        }

        // Hook 3: ModernStatusBarView.isIconVisible()
        module.hook(mIsIconVisible).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object self = chain.getThisObject();
            if (!bypassVisibleCheck && self instanceof View && hiddenSecondary.contains(self)) {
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

                boolean isTypeView = idMobileType != 0 && iv.getId() == idMobileType;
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
    }

    private void ensureNetMonitor(Context ctx) {
        if (netMonitorTried || ctx == null) return;
        netMonitorTried = true;
        Context app = ctx.getApplicationContext();
        if (app == null) app = ctx;
        try {
            baseTm = app.getSystemService(TelephonyManager.class);
        } catch (Throwable ignored) {
        }
        try {
            connMgr = app.getSystemService(ConnectivityManager.class);
            if (connMgr == null) return;
            Network active = connMgr.getActiveNetwork();
            defaultNetwork = active;
            cellularDefaultNet = isCellularOnlyCaps(active != null ? connMgr.getNetworkCapabilities(active) : null);

            netCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    defaultNetwork = network;
                    NetworkCapabilities nc = null;
                    try {
                        nc = connMgr != null ? connMgr.getNetworkCapabilities(network) : null;
                    } catch (Throwable ignored) {
                    }
                    onNetCapsUpdated(nc);
                }

                @Override
                public void onCapabilitiesChanged(Network network, NetworkCapabilities nc) {
                    defaultNetwork = network;
                    onNetCapsUpdated(nc);
                }

                @Override
                public void onLost(Network network) {
                    if (network == null || network.equals(defaultNetwork)) {
                        defaultNetwork = null;
                        onNetCapsUpdated(null);
                    }
                }

                @Override
                public void onUnavailable() {
                    defaultNetwork = null;
                    onNetCapsUpdated(null);
                }
            };
            connMgr.registerDefaultNetworkCallback(netCallback, MAIN);
            netMonitorRegistered = true;
            Log.i(TAG, "sb signal stack: net monitor ready cellular=" + cellularDefaultNet);
        } catch (Throwable t) {
            Log.w(TAG, "sb signal stack: net monitor unavailable", t);
        }
    }

    private void onNetCapsUpdated(NetworkCapabilities nc) {
        boolean next = isCellularOnlyCaps(nc);
        if (next == cellularDefaultNet) return;
        cellularDefaultNet = next;
        Log.i(TAG, "sb signal stack: net cellular=" + next);
        if (enabled) {
            refreshAll();
        }
    }

    private static boolean isCellularOnlyCaps(NetworkCapabilities nc) {
        return nc != null
                && nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                && !nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }

    private boolean isCellularDataActive(ViewGroup container, int dds) {
        boolean netCell;
        if (netMonitorRegistered) {
            netCell = cellularDefaultNet;
        } else {
            netCell = false;
            try {
                if (connMgr != null) {
                    Network active = connMgr.getActiveNetwork();
                    netCell = isCellularOnlyCaps(active != null ? connMgr.getNetworkCapabilities(active) : null);
                }
            } catch (Throwable ignored) {
            }
        }
        if (!netCell) return false;
        if (hasVisibleWifiSlot(container)) return false;
        return isMobileDataSettingEnabled(container.getContext(), dds);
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

    private boolean isMobileDataSettingEnabled(Context ctx, int dds) {
        if (baseTm != null) {
            try {
                TelephonyManager tm = baseTm;
                if (dds >= 0) {
                    if (cachedSubTm == null || cachedSubTmId != dds) {
                        cachedSubTm = baseTm.createForSubscriptionId(dds);
                        cachedSubTmId = dds;
                    }
                    if (cachedSubTm != null) tm = cachedSubTm;
                }
                return tm.isDataEnabled();
            } catch (Throwable ignored) {
            }
        }
        if (ctx != null) {
            try {
                ContentResolver cr = ctx.getContentResolver();
                if (dds >= 0) {
                    int subVal = Settings.Global.getInt(cr, "mobile_data" + dds, -1);
                    if (subVal >= 0) return subVal != 0;
                }
                return Settings.Global.getInt(cr, "mobile_data", 1) != 0;
            } catch (Throwable ignored) {
            }
        }
        return true;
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

    /**
     * 同步指定 StatusIconContainer 的双卡堆叠状态。
     * 返回 true 表示修改了可见性集合或子视图 LayoutParams，需要重新布局。
     */
    private boolean syncContainer(ViewGroup container) {
        ContainerState st = containers.get(container);
        if (st == null) {
            st = new ContainerState();
            containers.put(container, st);
        }
        resolveIdsIfNeeded(container);
        ensureNetMonitor(container.getContext());

        if (!enabled) {
            return restoreContainer(container, st, "disabled");
        }
        if (isMobileIgnored(container)) {
            return restoreContainer(container, st, "ignored");
        }

        // 零分配扫描容器内所有原始可见的 ModernStatusBarMobileView(slot="mobile")
        View first = null;
        View second = null;
        int count = 0;
        int n = container.getChildCount();
        for (int i = 0; i < n; i++) {
            View child = container.getChildAt(i);
            if (!clsMobileView.isInstance(child)) continue;
            if (!SLOT_MOBILE.equals(getSlot(child))) continue;
            if (!origIconVisible(child)) continue;
            if (isIconBlocked(child)) continue;
            count++;
            if (count == 1) {
                first = child;
            } else if (count == 2) {
                second = child;
            } else {
                break;
            }
        }

        if (count != 2 || first == null || second == null) {
            return restoreContainer(container, st, "count=" + count);
        }

        if (shouldSwapOrder(first, second)) {
            View tmp = first;
            first = second;
            second = tmp;
        }

        boolean layoutChanged = false;

        // 若宿主或副卡视图实例发生更换，先完整还原旧宿主与旧副卡
        if (st.active && (st.primaryView != first || st.secondaryView != second)) {
            layoutChanged |= restoreContainer(container, st, "views-changed");
        }

        if (!st.active) {
            if (!bindViews(container, st, first, second)) {
                return layoutChanged;
            }
            st.active = true;
            hiddenSecondary.add(second);
            layoutChanged = true;
            Log.i(TAG, "sb signal stack: active top=" + isTopBar(container)
                    + " kg=" + isKeyguardBar(container)
                    + " sub1=" + getSubId(first) + " sub2=" + getSubId(second));
        } else if (hiddenSecondary.add(second)) {
            layoutChanged = true;
        }

        int l1 = readSignalLevel(st.primarySignal);
        int l2 = readSignalLevel(st.secondarySignal);
        applyStackedDrawable(st, l1, l2);

        layoutChanged |= syncAuxViews(container, st);
        return layoutChanged;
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
     * 同步宿主上下数据箭头隐藏、#mobile_type（仅实际走移动数据时显示，iOS 风格自绘并顶/底双边严格齐平信号图标）、
     * #vivo_mobile_hd 右移防重叠与双卡 #mobile_roaming 漫游标识。
     */
    private boolean syncAuxViews(ViewGroup container, ContainerState st) {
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

        int stackedW = st.stackedDrawable != null
                ? st.stackedDrawable.getIntrinsicWidth()
                : Math.round(StackedSignalDrawable.WIDTH_DP * dp);
        int stackedH = st.stackedDrawable != null
                ? st.stackedDrawable.getIntrinsicHeight()
                : Math.round(StackedSignalDrawable.HEIGHT_DP * dp);
        int signalRowW = stackedW;

        boolean typeShowing = false;
        int typeRightEdge = signalRowW;

        // 1. 同步 #mobile_type：严格按数据网络三态显隐；移动数据活跃时用 iOS 风格 NetworkTypeDrawable 自绘并顶/底齐平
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
            int dds = safeDefaultDataSubId();
            boolean allowType = isCellularDataActive(container, dds);
            st.lastAllowType = allowType;

            if (!allowType) {
                // 连接 Wi-Fi 或关闭移动数据：一律隐藏 #mobile_type，宽度紧凑收回 14.8dp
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
                // 仅移动数据活跃态：优先取默认数据卡的网络制式
                int pResId = st.origPrimaryTypeResId;
                Drawable pOwnDrawable = st.origPrimaryTypeDrawable;
                boolean primaryHasOwn = st.origPrimaryTypeVis == View.VISIBLE
                        && (pResId != 0 || pOwnDrawable != null);

                int sResId = readTypeResId(sType);
                Drawable sDrawable = sType != null ? sType.getDrawable() : null;
                boolean secondaryHasOwn = sType != null
                        && sType.getVisibility() == View.VISIBLE
                        && (sResId != 0 || sDrawable != null);

                if (!primaryHasOwn && !secondaryHasOwn) {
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
                    boolean preferSecondary = dds >= 0 && sub2 == dds && sub1 != dds;
                    boolean useSecondary = preferSecondary
                            ? secondaryHasOwn
                            : (!primaryHasOwn && secondaryHasOwn);

                    int activeResId = useSecondary ? sResId : pResId;
                    String label = resolveNetworkLabel(res, activeResId);
                    int typeMarginStart = signalRowW + Math.round(TYPE_GAP_DP * dp);

                    if (label != null) {
                        // iOS 风格自绘 NetworkTypeDrawable：与 StackedSignalDrawable 共用 12.0dp 框，墨迹严格对齐 0.8~11.8dp
                        NetworkTypeDrawable ntd = st.networkTypeDrawable;
                        if (ntd == null) {
                            ntd = new NetworkTypeDrawable(dp);
                            st.networkTypeDrawable = ntd;
                        } else {
                            ntd.updateDensity(dp);
                        }
                        boolean labelChanged = ntd.setLabel(label);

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
                            } else if (labelChanged) {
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

                        int targetW = ntd.getIntrinsicWidth();
                        int targetH = stackedH;
                        if (pType.getScaleType() != ImageView.ScaleType.FIT_XY) {
                            pType.setScaleType(ImageView.ScaleType.FIT_XY);
                            changed = true;
                        }
                        changed |= applyTypeLayout(pType, targetW, targetH,
                                Gravity.START | Gravity.CENTER_VERTICAL, typeMarginStart);
                        typeShowing = true;
                        typeRightEdge = typeMarginStart + targetW;
                    } else {
                        // 无法识别的资源（如卫星图标等）安全回退原 Drawable
                        if (useSecondary) {
                            if (sDrawable != null && (st.mirroredTypeSource != sDrawable || st.mirroredTypeClone == null)) {
                                st.mirroredTypeSource = sDrawable;
                                st.mirroredTypeClone = cloneDrawable(sDrawable, res);
                            }
                            inInternalAuxUpdate = true;
                            try {
                                if (st.mirroredTypeClone != null && pType.getDrawable() != st.mirroredTypeClone) {
                                    pType.setImageDrawable(st.mirroredTypeClone);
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

        // 2. 若 #vivo_mobile_hd 可见，移至整体最右侧防重叠
        if (st.primaryHd != null && st.primaryHd.getVisibility() == View.VISIBLE) {
            int hdStart = typeRightEdge + Math.round((typeShowing ? 1.5f : 1.0f) * dp);
            changed |= applyFrameGravityAndMarginStart(st.primaryHd, Gravity.START | Gravity.CENTER_VERTICAL, hdStart);
        }

        // 3. 同步漫游 R（卡 1 或卡 2 任一漫游则宿主显示，位于最左侧独立 FrameLayout 天然不重叠）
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

        return changed;
    }

    private boolean restoreContainer(ViewGroup container, ContainerState st, String reason) {
        if (!st.active) {
            if (st.secondaryView != null && hiddenSecondary.remove(st.secondaryView)) {
                st.secondaryView = null;
                return true;
            }
            return false;
        }

        boolean changed = false;
        if (st.secondaryView != null) {
            changed |= hiddenSecondary.remove(st.secondaryView);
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

    private boolean isMobileIgnored(ViewGroup container) {
        try {
            Object obj = fIgnoredSlots.get(container);
            return obj instanceof Collection<?> && ((Collection<?>) obj).contains(SLOT_MOBILE);
        } catch (Throwable t) {
            return false;
        }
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

    private boolean shouldSwapOrder(View a, View b) {
        int subA = getSubId(a);
        int subB = getSubId(b);
        int slotA = safeSlotIndex(subA);
        int slotB = safeSlotIndex(subB);
        if (slotA >= 0 && slotB >= 0 && slotA != slotB) {
            return slotA > slotB;
        }
        if (subA >= 0 && subB >= 0 && subA != subB) {
            return subA > subB;
        }
        return false;
    }

    private static int safeSlotIndex(int subId) {
        if (subId < 0) return -1;
        try {
            return SubscriptionManager.getSlotIndex(subId);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static int safeDefaultDataSubId() {
        try {
            return SubscriptionManager.getDefaultDataSubscriptionId();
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
        idMobileHd = res.getIdentifier("vivo_mobile_hd", "id", SYSUI);
        idMobileRoaming = res.getIdentifier("mobile_roaming", "id", SYSUI);
        idMobileRoamingSpace = res.getIdentifier("mobile_roaming_space", "id", SYSUI);
        idInoutContainer = res.getIdentifier("inout_container", "id", SYSUI);
        idMobileIn = res.getIdentifier("mobile_in", "id", SYSUI);
        idMobileOut = res.getIdentifier("mobile_out", "id", SYSUI);
        idsResolved = idMobileSignal != 0;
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
            label = mapEntryNameToLabel(entry);
        } catch (Throwable ignored) {
        }
        typeLabelCache.put(resId, label != null ? label : LABEL_UNKNOWN);
        return label;
    }

    private static String mapEntryNameToLabel(String entry) {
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
        boolean active;
        boolean syncPending;
        boolean layoutSaved;
        boolean lastAllowType;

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
            int l1 = clampLevel(sim1Level);
            int l2 = clampLevel(sim2Level);
            if (l1 == level1 && l2 == level2) return false;
            level1 = l1;
            level2 = l2;
            invalidateSelf();
            return true;
        }

        private static int clampLevel(int lv) {
            if (lv <= 0) return 0;
            return Math.min(lv, 4);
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

    // ---------------- iOS 风格自绘网络制式 Drawable ----------------

    /**
     * iOS 风格轻巧无衬线网络制式标（5G / 5GA / 4G / 4G+ / 3G / 2G / H+ / H / E / G 等）：
     * - 采用无衬线轻中等字重 520（Typeface.create(SANS_SERIF, 520, false)），抗锯齿 + 亚像素渲染，
     *   字符间距微收 -0.02em，避免原 vivo 4.8dp 角标放大后偏粗肥；
     * - 与 StackedSignalDrawable 共用 12.0dp 高度框，用 Paint.getTextBounds 实测真实墨迹边界，
     *   精确缩放字号使字符真实墨迹高度等于 11.0dp，并以 baselineY = 11.8dp - bounds.bottom 绘制，
     *   确保顶部墨迹齐平信号第 4 格顶部（0.8dp）、底部墨迹齐平下排卡 2 底部（11.8dp）；
     * - 测量结果按 (label, boxHeight) 缓存，draw() 零分配；完整转发 setTintList / setColorFilter 跟随深浅色。
     */
    static final class NetworkTypeDrawable extends Drawable {
        private static final float HEIGHT_DP = StackedSignalDrawable.HEIGHT_DP;
        private static final float INK_BOTTOM_DP = StackedSignalDrawable.INK_BOTTOM_DP;
        private static final float INK_HEIGHT_DP = StackedSignalDrawable.INK_HEIGHT_DP;

        private static final int IOS_FONT_WEIGHT = 520;
        private static final float LETTER_SPACING = -0.02f;
        private static final float HORIZ_PAD_DP = 0.25f;
        private static final Typeface IOS_TYPEFACE = createIosTypeface();

        private static Typeface createIosTypeface() {
            try {
                return Typeface.create(Typeface.SANS_SERIF, IOS_FONT_WEIGHT, false);
            } catch (Throwable t) {
                return Typeface.SANS_SERIF;
            }
        }

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Rect textBounds = new Rect();

        private String label = "";
        private float density;
        private int intrinsicW = 1;
        private int intrinsicH = 1;
        private int alpha = 255;

        private String cachedMeasureLabel;
        private float cachedMeasureBoxH = -1f;
        private float cachedTextSize;
        private int cachedBoundsLeft;
        private int cachedBoundsWidth = 1;
        private int cachedBoundsBottom;

        private ColorFilter userFilter;
        private ColorStateList tintList;
        private BlendMode tintBlendMode = BlendMode.SRC_IN;
        private ColorFilter tintFilter;
        private int lastTintColor;
        private BlendMode lastTintMode;
        private boolean hasTintFilter;

        NetworkTypeDrawable(float density) {
            paint.setTypeface(IOS_TYPEFACE);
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
            cachedMeasureLabel = null;
            recomputeIntrinsics();
            invalidateSelf();
            return true;
        }

        private void recomputeIntrinsics() {
            intrinsicH = Math.max(1, Math.round(HEIGHT_DP * density));
            if (label.isEmpty()) {
                intrinsicW = 1;
                return;
            }
            ensureMeasured(intrinsicH);
            int padPx = Math.max(1, Math.round(HORIZ_PAD_DP * density));
            intrinsicW = Math.max(1, cachedBoundsWidth + padPx * 2);
        }

        private void ensureMeasured(float boxHeightPx) {
            if (label.isEmpty() || boxHeightPx <= 0f) return;
            if (label.equals(cachedMeasureLabel)
                    && Math.abs(boxHeightPx - cachedMeasureBoxH) < 0.01f) {
                return;
            }
            float sy = boxHeightPx / HEIGHT_DP;
            float targetInkH = INK_HEIGHT_DP * sy;

            // 依据 getTextBounds 实测字符墨迹真实上下界做两轮收敛，确保墨迹净高精确等于 11.0dp
            float size = Math.max(1f, targetInkH * 1.4f);
            paint.setTextSize(size);
            paint.getTextBounds(label, 0, label.length(), textBounds);
            int h = textBounds.height();
            if (h > 0) {
                size = size * (targetInkH / h);
                paint.setTextSize(size);
                paint.getTextBounds(label, 0, label.length(), textBounds);
                h = textBounds.height();
                if (h > 0 && Math.abs(h - targetInkH) > 0.5f) {
                    size = size * (targetInkH / h);
                    paint.setTextSize(size);
                    paint.getTextBounds(label, 0, label.length(), textBounds);
                }
            }

            cachedMeasureLabel = label;
            cachedMeasureBoxH = boxHeightPx;
            cachedTextSize = size;
            cachedBoundsLeft = textBounds.left;
            cachedBoundsWidth = Math.max(1, textBounds.width());
            cachedBoundsBottom = textBounds.bottom;
        }

        @Override
        public void draw(Canvas canvas) {
            if (label.isEmpty()) return;
            Rect b = getBounds();
            if (b.isEmpty()) return;

            float boxH = b.height();
            ensureMeasured(boxH);
            paint.setTextSize(cachedTextSize);
            paint.setColor(0xFFFFFFFF);
            paint.setAlpha(alpha);

            float sy = boxH / HEIGHT_DP;
            float baselineY = b.top + INK_BOTTOM_DP * sy - cachedBoundsBottom;
            float drawX = b.left + (b.width() - cachedBoundsWidth) * 0.5f - cachedBoundsLeft;
            canvas.drawText(label, drawX, baselineY, paint);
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
