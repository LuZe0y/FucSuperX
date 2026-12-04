package io.luze0y.islandglass;

import android.app.Application;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.os.UserHandle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * 普通通知上原子岛（OriginOS 7 / SystemUIPlugin 17.0.8.42）。
 *
 * 绝不在 system_server 进程加载或初始化；仅挂载于：
 * 1. com.android.systemui 插件 ClassLoader：
 *    - PluginNotificationListenerImpl.onNotificationPosted / onNotificationRemoved：
 *      过滤普通通知并构造带 fsx_noti_ 前缀的 IslandDataBean 通过 IslandServiceProxy.postIslandDataBean 发岛/删岛；
 *    - VivoSuperXNotificationPolicy.shouldHeadsUp：开启替代原生横幅时返回 -1 杜绝双弹。
 * 2. com.vivo.systemuiplugin:island 进程：
 *    - IslandUtils.isClickable / AtomSideIslandTemplate 点击展开大卡（仅限 fsx_noti_ 前缀）；
 *    - NewSuperXLoader.generateCardView 渲染普通通知详情大卡（纯原生 View，无 RemoteViews 兼容风险，
 *      自动适配液态玻璃深浅色反色与原版黑底，点击通过 BigCardLoadUtils.startCardClickPendingIntent 跳转）。
 */
final class IslandNotice {
    private static final String TAG = "FucSuperX";

    // ===== 固定共享配置契约（与 SettingsActivity / UI 页面严格一致）=====
    static final String PROP_ON = "persist.land.island_noti_on";
    static final String PROP_MODE = "persist.land.island_noti_mode";
    static final String PROP_PKGS = "persist.land.island_noti_pkgs";
    static final String PROP_AUTO_HIDE = "persist.land.island_noti_auto_hide";
    static final String PROP_DURATION = "persist.land.island_noti_duration";
    static final String PROP_SUPPRESS_HU = "persist.land.island_noti_suppress_hu";
    static final String PROP_BIG_CARD = "persist.land.island_noti_big_card";
    static final String PROP_LOCKSCREEN = "persist.land.island_noti_lockscreen";

    static final String MODE_CUSTOM = "custom";
    static final String MODE_ALL = "all";

    static final String ID_PREFIX = "fsx_noti_";

    private static final int DURATION_DEFAULT = 5;
    private static final int DURATION_MIN = 3;
    private static final int DURATION_MAX = 15;

    /** Android 16 Notification.FLAG_PROMOTED_ONGOING (1 << 18 = 0x40000). */
    private static final int FLAG_PROMOTED_ONGOING = 0x00040000;

    private static final String BUSINESS_NEW_SUPER_X = "BUSINESS_NEW_SUPER_X";
    private static final int ATOM_ISLAND_COMBINATION = 2;
    private static final int PRIORITY_NORMAL_NOTI = 4; // 低于通话(1/2)与导航/实况/SuperX(3)
    private static final int LEFT_TEMPLATE_ICON_TEXT = 1; // 左翼：图标 + 单行文字（双岛自动收起文字保留图标）
    private static final int LEFT_TEMPLATE_ICON = 101;    // 左翼：仅图标（短单段文案兜底）
    private static final int RIGHT_TEMPLATE_TEXT = 102;   // 右翼：单行文字
    private static final int OP_POST = 0;
    private static final int OP_DELETE = 2;

    private static final int ICON_MAX_PX = 96;
    private static final int LEFT_VISUAL_MAX = 14;  // 约 7 个汉字或 14 个英文（配合 20dp 图标贴合 133dp 左翼上限）
    private static final int RIGHT_VISUAL_MAX = 18; // 约 9 个汉字或 18 个英文（贴合 133dp 右翼上限，与左翼均衡）
    private static final int PAYLOAD_TITLE_MAX_LEN = 160;
    private static final int PAYLOAD_BODY_MAX_LEN = 600;
    private static final int PAYLOAD_APP_MAX_LEN = 64;

    // 插件侧精确类名（已核验 SystemUIPlugin 17.0.8.42）
    private static final String CLS_NOTI_LISTENER = "com.vivo.systemuiplugin.systemui.statusbar.notification.PluginNotificationListenerImpl";
    private static final String CLS_HU_POLICY = "com.vivo.systemuiplugin.notification.superx.policy.VivoSuperXNotificationPolicy";
    private static final String CLS_ISLAND_PROXY = "com.vivo.systemuiplugin.systemui.islands.IslandServiceProxy";
    private static final String CLS_ISLAND_DATA_BEAN = "com.vivo.island.bean.IslandDataBean";
    private static final String CLS_LEFT_BEAN = "com.vivo.island.bean.LeftIslandBean";
    private static final String CLS_RIGHT_BEAN = "com.vivo.island.bean.RightIslandBean";
    private static final String CLS_SUPERX_UTILS = "com.vivo.notification.template.v2.SuperXUtils";
    private static final String CLS_SUPERX_TPL_UTILS = "com.vivo.notification.template.v2.SuperXTemplateUtils";

    // :island 进程精确类名（已核验 SystemUIPlugin 17.0.8.42）
    private static final String CLS_ISLAND_UTILS = "com.vivo.island.utils.IslandUtils";
    private static final String CLS_BIG_CARD_UTILS = "com.vivo.island.utils.BigCardLoadUtils";
    private static final String CLS_NEW_SUPERX_LOADER = "com.vivo.island.data.NewSuperXLoader";
    private static final String CLS_ATOM_BEAN = "com.vivo.island.data.AtomIslandsBean";
    private static final String CLS_DATA_CTRL = "com.vivo.island.data.AtomIslandsDataController";
    private static final String CLS_SIDE_TEMPLATE = "com.vivo.island.template.AtomSideIslandTemplate";
    private static final String CLS_CAPSULE_CONTENT_VIEW = "com.vivo.island.view.CapsuleContentView";

    private static final Set<String> IGNORED_SYSTEM_PKGS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "android",
            "com.android.systemui",
            "com.vivo.systemuiplugin",
            "com.google.android.setupwizard",
            "com.android.incallui",
            "com.android.egg"
    )));

    private static final class Snapshot {
        static final Snapshot DISABLED = new Snapshot(
                false, false, true, Collections.emptySet(),
                true, DURATION_DEFAULT, true, true, false);

        final boolean on;
        final boolean allowAll;
        final boolean custom;
        final Set<String> pkgs;
        final boolean autoHide;
        final int durationSec;
        final boolean suppressHu;
        final boolean bigCard;
        final boolean lockscreen;

        Snapshot(boolean on, boolean allowAll, boolean custom, Set<String> pkgs,
                 boolean autoHide, int durationSec, boolean suppressHu,
                 boolean bigCard, boolean lockscreen) {
            this.on = on;
            this.allowAll = allowAll;
            this.custom = custom;
            this.pkgs = pkgs;
            this.autoHide = autoHide;
            this.durationSec = durationSec;
            this.suppressHu = suppressHu;
            this.bigCard = bigCard;
            this.lockscreen = lockscreen;
        }
    }

    private static final class NoticeContent {
        final String appName;
        final String title;
        final String bodyFull;
        final String capsuleLeft;
        final String capsuleRight;
        final long whenMs;

        NoticeContent(String appName, String title, String bodyFull,
                      String capsuleLeft, String capsuleRight, long whenMs) {
            this.appName = appName;
            this.title = title;
            this.bodyFull = bodyFull;
            this.capsuleLeft = capsuleLeft;
            this.capsuleRight = capsuleRight;
            this.whenMs = whenMs;
        }
    }

    private static final class SysuiReflect {
        final Object proxyInstance;
        final Method mPostIslandDataBean;

        final Method mBeanCreateDefault;
        final Method mBeanSetOperation;
        final Method mBeanSetId;
        final Method mBeanSetBusinessKey;
        final Method mBeanSetAtomIslandsType;
        final Method mBeanSetPriority;
        final Method mBeanSetScrollRemove;
        final Method mBeanSetSourcePkg;
        final Method mBeanSetLandingInfo;
        final Method mBeanSetIslandClick;
        final Method mBeanSetClickResp;
        final Method mBeanSetLeftIsland;
        final Method mBeanSetRightIsland;
        final Method mBeanSetShowTime;
        final Method mBeanSetTimeout;
        final Method mBeanSetUserId;
        final Method mBeanSetSupportKeyguardShow;
        final Method mBeanSetBusinessFeature;
        final Method mBeanSetTimestamp;
        final Method mBeanSetSupportNewNode;
        final Method mBeanSetNewNode;
        final Method mBeanSetDependExposure;

        final Method mLeftCreate;
        final Method mLeftSetTemplate;
        final Method mLeftSetIcon;
        final Method mLeftSetContent;

        final Method mRightCreate;
        final Method mRightSetTemplate;
        final Method mRightSetContent;

        final Method mIsSuperX;
        final Method mShouldLiveConvert;
        final Method mIsLiveNoti;

        SysuiReflect(ClassLoader cl) throws Throwable {
            Class<?> cProxy = Class.forName(CLS_ISLAND_PROXY, false, cl);
            Class<?> cBean = Class.forName(CLS_ISLAND_DATA_BEAN, false, cl);
            Class<?> cLeft = Class.forName(CLS_LEFT_BEAN, false, cl);
            Class<?> cRight = Class.forName(CLS_RIGHT_BEAN, false, cl);

            Field fInst = findField(cProxy, "INSTANCE");
            if (fInst == null) throw new NoSuchFieldException("IslandServiceProxy.INSTANCE");
            proxyInstance = fInst.get(null);
            mPostIslandDataBean = requireMethod(cProxy, "postIslandDataBean", cBean);

            mBeanCreateDefault = requireMethod(cBean, "createDefaultModel");
            mBeanSetOperation = requireMethod(cBean, "setOperation", int.class);
            mBeanSetId = requireMethod(cBean, "setId", String.class);
            mBeanSetBusinessKey = requireMethod(cBean, "setBusinessKey", String.class);
            mBeanSetAtomIslandsType = requireMethod(cBean, "setAtomIslandsType", int.class);
            mBeanSetPriority = requireMethod(cBean, "setPriority", int.class);
            mBeanSetScrollRemove = requireMethod(cBean, "setScrollRemove", boolean.class);
            mBeanSetSourcePkg = requireMethod(cBean, "setSourcePackageName", String.class);
            mBeanSetLandingInfo = findMethod(cBean, "setLandingInfo", String.class);
            mBeanSetIslandClick = requireMethod(cBean, "setIslandClick", int.class);
            mBeanSetClickResp = requireMethod(cBean, "setClickIslandResp", PendingIntent.class);
            mBeanSetLeftIsland = requireMethod(cBean, "setLeftIsland", cLeft);
            mBeanSetRightIsland = requireMethod(cBean, "setRightIsland", cRight);
            mBeanSetShowTime = requireMethod(cBean, "setShowTime", int.class);
            mBeanSetTimeout = requireMethod(cBean, "setTimeout", long.class);
            mBeanSetUserId = requireMethod(cBean, "setUserId", int.class);
            mBeanSetSupportKeyguardShow = requireMethod(cBean, "setSupportKeyguardShow", boolean.class);
            mBeanSetBusinessFeature = findMethod(cBean, "setBusinessFeature", String.class);
            mBeanSetTimestamp = findMethod(cBean, "setTimestamp", long.class);
            mBeanSetSupportNewNode = findMethod(cBean, "setSupportNewNode", boolean.class);
            mBeanSetNewNode = findMethod(cBean, "setNewNode", int.class);
            mBeanSetDependExposure = findMethod(cBean, "setDependExposure", boolean.class);

            mLeftCreate = requireMethod(cLeft, "createLeftIslandBeanModel");
            mLeftSetTemplate = requireMethod(cLeft, "setLeftTemplate", int.class);
            mLeftSetIcon = requireMethod(cLeft, "setLeftIcon", Icon.class);
            mLeftSetContent = requireMethod(cLeft, "setLeftContent", CharSequence.class);

            mRightCreate = requireMethod(cRight, "createRightIslandBeanModel");
            mRightSetTemplate = requireMethod(cRight, "setRightTemplate", int.class);
            mRightSetContent = requireMethod(cRight, "setRightContent", CharSequence.class);

            Method isSuperX = null, shouldLive = null, isLive = null;
            try {
                Class<?> cSx = Class.forName(CLS_SUPERX_UTILS, false, cl);
                isSuperX = findMethod(cSx, "isSuperXNotification", StatusBarNotification.class);
                shouldLive = findMethod(cSx, "shouldLiveUpdateConvertToIsland", StatusBarNotification.class);
            } catch (Throwable ignored) {
            }
            try {
                Class<?> cTpl = Class.forName(CLS_SUPERX_TPL_UTILS, false, cl);
                isLive = findMethod(cTpl, "isLiveNotification", StatusBarNotification.class);
            } catch (Throwable ignored) {
            }
            mIsSuperX = isSuperX;
            mShouldLiveConvert = shouldLive;
            mIsLiveNoti = isLive;
        }
    }

    private static final class IslandReflect {
        final Method mBeanGetId;
        final Method mBeanGetIslandClick;
        final Method mBeanGetClickResp;
        final Method mBeanGetLeftIcon;
        final Method mBeanGetBusinessFeature;
        final Method mBeanGetRightContent;
        final Method mBeanGetSourcePkg;
        final Method mBeanGetTimestamp;

        final Method mCapsuleSetContentView;
        final Method mBigCardGetInstance;
        final Method mBigCardStartPendingIntent;
        final Method mIslandUtilsStartPendingIntent;
        final Method mDataCtrlGetInstance;
        final Method mDataCtrlHandleClick;

        IslandReflect(ClassLoader cl) throws Throwable {
            Class<?> cBean = Class.forName(CLS_ATOM_BEAN, false, cl);
            Class<?> cCap = Class.forName(CLS_CAPSULE_CONTENT_VIEW, false, cl);
            Class<?> cBig = Class.forName(CLS_BIG_CARD_UTILS, false, cl);
            Class<?> cUtils = Class.forName(CLS_ISLAND_UTILS, false, cl);
            Class<?> cCtrl = Class.forName(CLS_DATA_CTRL, false, cl);

            mBeanGetId = requireMethod(cBean, "getId");
            mBeanGetIslandClick = requireMethod(cBean, "getIslandClick");
            mBeanGetClickResp = requireMethod(cBean, "getClickIslandResp");
            mBeanGetLeftIcon = requireMethod(cBean, "getLeftIcon");
            mBeanGetBusinessFeature = findMethod(cBean, "getBusinessFeature");
            mBeanGetRightContent = findMethod(cBean, "getRightContent");
            mBeanGetSourcePkg = findMethod(cBean, "getSourcePackageName");
            mBeanGetTimestamp = findMethod(cBean, "getTimestamp");

            mCapsuleSetContentView = requireMethod(cCap, "setContentView", View.class);
            mBigCardGetInstance = findMethod(cBig, "getInstance");
            mBigCardStartPendingIntent = findMethod(cBig, "startCardClickPendingIntent", PendingIntent.class);
            mIslandUtilsStartPendingIntent = findMethod(cUtils, "startPendingIntent", Context.class, PendingIntent.class);
            mDataCtrlGetInstance = findMethod(cCtrl, "getInstance");
            mDataCtrlHandleClick = findMethod(cCtrl, "handleIslandClickEvent", int.class);
        }
    }

    private static volatile Snapshot snapshot = Snapshot.DISABLED;
    private static final AtomicBoolean SUBSCRIBED = new AtomicBoolean(false);
    private static final AtomicInteger NODE_SEQ = new AtomicInteger(1);

    private static final Set<ClassLoader> HOOKED_SYSUI = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<ClassLoader> HOOKED_ISLAND = Collections.newSetFromMap(new WeakHashMap<>());

    private static volatile SysuiReflect sysuiRef;
    private static volatile IslandReflect islandRef;
    private static volatile Method mGetActivityAsUser;
    private static volatile boolean getActivityAsUserResolved;
    private static volatile Method mUserGetIdentifier;
    private static volatile boolean userGetIdentifierResolved;

    /** sbn.getKey() -> islandId（已发上岛的普通通知映射，用于通知移除或总开关关闭时同步删岛）。 */
    private static final ConcurrentHashMap<String, String> ACTIVE_IDS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> APP_LABEL_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Icon> APP_ICON_CACHE = new ConcurrentHashMap<>();

    private IslandNotice() {
    }

    /** 初始化内存快照并订阅远程偏好（幂等，严禁在 system_server 调用）。 */
    static void init() {
        reload();
        if (SUBSCRIBED.compareAndSet(false, true)) {
            Conf.subscribe(k -> {
                if (k != null && k.startsWith("island_noti_")) {
                    boolean wasOn = snapshot.on;
                    reload();
                    Snapshot s = snapshot;
                    Log.i(TAG, "[IslandNotice] config updated: key=" + k
                            + " on=" + s.on
                            + " mode=" + (s.allowAll ? MODE_ALL : MODE_CUSTOM)
                            + " pkgs=" + s.pkgs.size()
                            + " autoHide=" + s.autoHide
                            + " dur=" + s.durationSec
                            + " suppressHu=" + s.suppressHu
                            + " bigCard=" + s.bigCard
                            + " lock=" + s.lockscreen);
                    if (wasOn && !s.on) {
                        clearAllPostedIslandsAsync();
                    }
                }
            });
        }
    }

    /** 从 Conf 重新加载不可变快照并原子替换。 */
    static void reload() {
        try {
            updateSnapshot(
                    Conf.get(PROP_ON, "0"),
                    Conf.get(PROP_MODE, MODE_CUSTOM),
                    Conf.get(PROP_PKGS, ""),
                    Conf.get(PROP_AUTO_HIDE, "1"),
                    Conf.get(PROP_DURATION, String.valueOf(DURATION_DEFAULT)),
                    Conf.get(PROP_SUPPRESS_HU, "1"),
                    Conf.get(PROP_BIG_CARD, "1"),
                    Conf.get(PROP_LOCKSCREEN, "0")
            );
        } catch (Throwable t) {
            Log.w(TAG, "[IslandNotice] reload failed, keeping previous snapshot", t);
        }
    }

    /** 根据原始字符串构建不可变快照（无 UI 依赖）。 */
    static void updateSnapshot(String onRaw, String modeRaw, String pkgsRaw,
                               String autoHideRaw, String durationRaw,
                               String suppressHuRaw, String bigCardRaw,
                               String lockscreenRaw) {
        boolean on = parseBool(onRaw, false);
        if (!on) {
            snapshot = Snapshot.DISABLED;
            return;
        }
        String modeTrim = modeRaw == null ? "" : modeRaw.trim();
        boolean allowAll = MODE_ALL.equalsIgnoreCase(modeTrim);
        boolean custom = !allowAll;
        Set<String> pkgs = custom ? parsePkgs(pkgsRaw) : Collections.emptySet();
        boolean autoHide = parseBool(autoHideRaw, true);
        int durationSec = parseDuration(durationRaw);
        boolean suppressHu = parseBool(suppressHuRaw, true);
        boolean bigCard = parseBool(bigCardRaw, true);
        boolean lockscreen = parseBool(lockscreenRaw, false);
        snapshot = new Snapshot(true, allowAll, custom, pkgs,
                autoHide, durationSec, suppressHu, bigCard, lockscreen);
    }

    private static boolean parseBool(String raw, boolean def) {
        if (raw == null) return def;
        String t = raw.trim();
        if (t.isEmpty()) return def;
        if ("1".equals(t) || "true".equalsIgnoreCase(t)) return true;
        if ("0".equals(t) || "false".equalsIgnoreCase(t)) return false;
        return def;
    }

    private static int parseDuration(String raw) {
        if (raw == null) return DURATION_DEFAULT;
        try {
            int v = Integer.parseInt(raw.trim());
            return Math.max(DURATION_MIN, Math.min(DURATION_MAX, v));
        } catch (Throwable ignored) {
            return DURATION_DEFAULT;
        }
    }

    static Set<String> parsePkgs(String raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptySet();
        Set<String> set = new HashSet<>();
        int start = 0;
        int len = raw.length();
        while (start <= len) {
            int comma = raw.indexOf(',', start);
            int end = comma < 0 ? len : comma;
            if (end > start) {
                String pkg = raw.substring(start, end).trim();
                if (!isIgnoredSystemPkg(pkg)) {
                    set.add(pkg);
                }
            }
            if (comma < 0) break;
            start = comma + 1;
        }
        return set.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(set);
    }

    /** 排除系统底层黑名单包（保留 com.android.shell 便于真机测试）。 */
    static boolean isIgnoredSystemPkg(String pkg) {
        if (pkg == null) return true;
        String trimmed = pkg.trim();
        return trimmed.isEmpty() || IGNORED_SYSTEM_PKGS.contains(trimmed);
    }

    // =========================================================================
    // 1. com.android.systemui 插件侧安装（监听通知 + 抑制原生横幅）
    // =========================================================================

    static void installSysuiPlugin(XposedModule module, ClassLoader cl) {
        if (module == null || cl == null) return;
        synchronized (HOOKED_SYSUI) {
            if (!HOOKED_SYSUI.add(cl)) return;
        }
        try {
            sysuiRef = new SysuiReflect(cl);
        } catch (Throwable t) {
            warn(module, "[IslandNotice] sysui reflect init failed", t);
            return;
        }

        // Hook 1: PluginNotificationListenerImpl.onNotificationPosted & onNotificationRemoved
        try {
            Class<?> cListener = Class.forName(CLS_NOTI_LISTENER, false, cl);
            Method mPosted = findMethod(cListener, "onNotificationPosted",
                    StatusBarNotification.class, NotificationListenerService.RankingMap.class);
            if (mPosted != null) {
                module.hook(mPosted).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object ret = chain.proceed();
                    try {
                        Object a0 = chain.getArg(0);
                        Object a1 = chain.getArg(1);
                        if (a0 instanceof StatusBarNotification) {
                            NotificationListenerService.RankingMap rm =
                                    a1 instanceof NotificationListenerService.RankingMap
                                            ? (NotificationListenerService.RankingMap) a1 : null;
                            onNotificationPosted((StatusBarNotification) a0, rm);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "[IslandNotice] onNotificationPosted hook error", t);
                    }
                    return ret;
                });
                info(module, "[IslandNotice] hook installed [sysui]: " + CLS_NOTI_LISTENER + ".onNotificationPosted");
            } else {
                warn(module, "[IslandNotice] method not found: onNotificationPosted", null);
            }

            Method mRemoved = findMethod(cListener, "onNotificationRemoved",
                    StatusBarNotification.class, NotificationListenerService.RankingMap.class, int.class);
            if (mRemoved != null) {
                module.hook(mRemoved).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object ret = chain.proceed();
                    try {
                        Object a0 = chain.getArg(0);
                        if (a0 instanceof StatusBarNotification) {
                            onNotificationRemoved((StatusBarNotification) a0);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "[IslandNotice] onNotificationRemoved hook error", t);
                    }
                    return ret;
                });
                info(module, "[IslandNotice] hook installed [sysui]: " + CLS_NOTI_LISTENER + ".onNotificationRemoved");
            } else {
                warn(module, "[IslandNotice] method not found: onNotificationRemoved", null);
            }
        } catch (Throwable t) {
            warn(module, "[IslandNotice] hook PluginNotificationListenerImpl failed", t);
        }

        // Hook 2: VivoSuperXNotificationPolicy.shouldHeadsUp（抑制原生悬浮横幅，避免双弹）
        try {
            Class<?> cPolicy = Class.forName(CLS_HU_POLICY, false, cl);
            Method mHeadsUp = findMethod(cPolicy, "shouldHeadsUp", StatusBarNotification.class);
            if (mHeadsUp != null) {
                module.hook(mHeadsUp).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    try {
                        Snapshot s = snapshot;
                        if (s.on && s.suppressHu) {
                            Object a0 = chain.getArg(0);
                            if (a0 instanceof StatusBarNotification) {
                                StatusBarNotification sbn = (StatusBarNotification) a0;
                                if ((s.lockscreen || !isKeyguardLocked())
                                        && shouldHandleNotification(sbn, null, s)) {
                                    Log.i(TAG, "[IslandNotice] suppressHeadsUp pkg=" + sbn.getPackageName()
                                            + " key=" + sbn.getKey());
                                    return Integer.valueOf(-1);
                                }
                            }
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "[IslandNotice] shouldHeadsUp hook error", t);
                    }
                    return chain.proceed();
                });
                info(module, "[IslandNotice] hook installed [sysui]: " + CLS_HU_POLICY + ".shouldHeadsUp");
            } else {
                warn(module, "[IslandNotice] method not found: shouldHeadsUp", null);
            }
        } catch (Throwable t) {
            warn(module, "[IslandNotice] hook VivoSuperXNotificationPolicy failed", t);
        }
    }

    private static boolean shouldHandleNotification(
            StatusBarNotification sbn,
            NotificationListenerService.RankingMap rankingMap,
            Snapshot s) {
        if (!s.on || sbn == null) return false;
        Notification n = sbn.getNotification();
        if (n == null) return false;

        String pkg = sbn.getPackageName();
        if (isIgnoredSystemPkg(pkg)) return false;
        if (!s.allowAll && !(s.custom && s.pkgs.contains(pkg))) return false;

        int flags = n.flags;
        if (sbn.isOngoing()
                || (flags & Notification.FLAG_ONGOING_EVENT) != 0
                || (flags & Notification.FLAG_FOREGROUND_SERVICE) != 0
                || (flags & Notification.FLAG_GROUP_SUMMARY) != 0
                || (flags & FLAG_PROMOTED_ONGOING) != 0) {
            return false;
        }

        // 跳过媒体、通话、进度条等实况/系统特殊样式
        Bundle extras = n.extras;
        if (extras != null) {
            if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return false;
            String tpl = extras.getString(Notification.EXTRA_TEMPLATE);
            if (tpl != null && (tpl.endsWith("$MediaStyle")
                    || tpl.endsWith("$CallStyle")
                    || tpl.endsWith("$ProgressStyle")
                    || tpl.endsWith("$DecoratedMediaCustomViewStyle"))) {
                return false;
            }
        }
        if (Notification.CATEGORY_CALL.equals(n.category)
                || Notification.CATEGORY_TRANSPORT.equals(n.category)
                || Notification.CATEGORY_NAVIGATION.equals(n.category)) {
            return false;
        }

        // 跳过极低优先级 / 静音静默通知
        if (isMinPriority(n)) return false;
        if (rankingMap != null) {
            try {
                NotificationListenerService.Ranking ranking = new NotificationListenerService.Ranking();
                if (rankingMap.getRanking(sbn.getKey(), ranking)) {
                    if (ranking.getImportance() <= NotificationManager.IMPORTANCE_MIN
                            || ranking.isSuspended()) {
                        return false;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 跳过原生 SuperX / LiveUpdate 实况通知（绝不干扰）
        if (isSystemSuperXOrLive(sbn)) return false;

        // 必须存在有效标题或正文
        NoticeContent content = extractContent(currentContext(), sbn);
        return !content.title.isEmpty() || !content.bodyFull.isEmpty();
    }

    @SuppressWarnings("deprecation")
    private static boolean isMinPriority(Notification n) {
        return n.priority <= Notification.PRIORITY_MIN;
    }

    private static boolean isSystemSuperXOrLive(StatusBarNotification sbn) {
        Bundle extras = sbn.getNotification().extras;
        if (extras != null) {
            if (extras.containsKey("notification.superx.operation")
                    || extras.containsKey("island.superx.operation")
                    || extras.containsKey("vivo.superx.notification")) {
                return true;
            }
        }
        SysuiReflect ref = sysuiRef;
        if (ref == null) return false;
        try {
            if (ref.mIsSuperX != null && Boolean.TRUE.equals(ref.mIsSuperX.invoke(null, sbn))) {
                return true;
            }
            if (ref.mIsLiveNoti != null && Boolean.TRUE.equals(ref.mIsLiveNoti.invoke(null, sbn))) {
                return true;
            }
            if (ref.mShouldLiveConvert != null && Boolean.TRUE.equals(ref.mShouldLiveConvert.invoke(null, sbn))) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void onNotificationPosted(
            StatusBarNotification sbn,
            NotificationListenerService.RankingMap rankingMap) {
        Snapshot s = snapshot;
        String key = sbn.getKey();
        if (key == null || key.isEmpty()) return;

        if (!shouldHandleNotification(sbn, rankingMap, s)) {
            String prevId = ACTIVE_IDS.remove(key);
            if (prevId != null) {
                sendDelete(prevId);
            }
            return;
        }

        SysuiReflect ref = sysuiRef;
        Context ctx = currentContext();
        if (ref == null || ctx == null) return;

        try {
            NoticeContent content = extractContent(ctx, sbn);
            if (content.title.isEmpty() && content.bodyFull.isEmpty()) return;

            String pkg = sbn.getPackageName();
            String islandId = buildIslandId(key);
            long now = System.currentTimeMillis();

            Object bean = ref.mBeanCreateDefault.invoke(null);
            ref.mBeanSetOperation.invoke(bean, OP_POST);
            ref.mBeanSetId.invoke(bean, islandId);
            ref.mBeanSetBusinessKey.invoke(bean, BUSINESS_NEW_SUPER_X);
            ref.mBeanSetAtomIslandsType.invoke(bean, ATOM_ISLAND_COMBINATION);
            ref.mBeanSetPriority.invoke(bean, PRIORITY_NORMAL_NOTI);
            ref.mBeanSetScrollRemove.invoke(bean, Boolean.TRUE);
            ref.mBeanSetSourcePkg.invoke(bean, pkg);
            if (ref.mBeanSetLandingInfo != null) {
                JSONObject landing = new JSONObject();
                landing.put("pkgName", pkg);
                landing.put("type", "app");
                landing.put("isDeepLink", false);
                ref.mBeanSetLandingInfo.invoke(bean, landing.toString());
            }
            if (ref.mBeanSetTimestamp != null) {
                ref.mBeanSetTimestamp.invoke(bean, now);
            }
            int userId = resolveUserId(sbn);
            ref.mBeanSetUserId.invoke(bean, userId);
            ref.mBeanSetSupportKeyguardShow.invoke(bean, s.lockscreen);
            if (ref.mBeanSetDependExposure != null) {
                ref.mBeanSetDependExposure.invoke(bean, Boolean.FALSE);
            }
            if (ref.mBeanSetSupportNewNode != null && ref.mBeanSetNewNode != null) {
                ref.mBeanSetSupportNewNode.invoke(bean, Boolean.TRUE);
                ref.mBeanSetNewNode.invoke(bean, NODE_SEQ.incrementAndGet());
            }

            // 自动收回 vs 常驻直到通知清除（核验自 AtomIslandsDataReceiver / AbstractNotificationHandler）
            if (s.autoHide) {
                int sec = s.durationSec;
                ref.mBeanSetShowTime.invoke(bean, sec);
                ref.mBeanSetTimeout.invoke(bean, now + sec * 1000L);
            } else {
                ref.mBeanSetShowTime.invoke(bean, Integer.MAX_VALUE);
                ref.mBeanSetTimeout.invoke(bean, now + ((long) Integer.MAX_VALUE) * 1000L);
            }

            // 点击行为：bigCard=true -> 0 展开大卡；bigCard=false -> 1 直接跳转 PendingIntent
            PendingIntent clickPi = resolveClickIntent(ctx, sbn, islandId);
            ref.mBeanSetClickResp.invoke(bean, clickPi);
            if (s.bigCard) {
                ref.mBeanSetIslandClick.invoke(bean, 0);
            } else {
                ref.mBeanSetIslandClick.invoke(bean, clickPi != null ? 1 : 2);
            }

            // 胶囊左翼（图标 + 标题/应用名）与右翼（正文摘要），围绕前置摄像头视觉均衡
            Object left = ref.mLeftCreate.invoke(null);
            if (!content.capsuleLeft.isEmpty()) {
                ref.mLeftSetTemplate.invoke(left, LEFT_TEMPLATE_ICON_TEXT);
                ref.mLeftSetContent.invoke(left, content.capsuleLeft);
            } else {
                ref.mLeftSetTemplate.invoke(left, LEFT_TEMPLATE_ICON);
            }
            Icon icon = extractSafeIcon(ctx, sbn);
            ref.mLeftSetIcon.invoke(left, icon);
            ref.mBeanSetLeftIsland.invoke(bean, left);

            Object right = ref.mRightCreate.invoke(null);
            ref.mRightSetTemplate.invoke(right, RIGHT_TEMPLATE_TEXT);
            ref.mRightSetContent.invoke(right, content.capsuleRight);
            ref.mBeanSetRightIsland.invoke(bean, right);

            // 跨进程安全载体：通过未使用的 businessFeature String 传递轻量 JSON 给 :island 大卡渲染
            if (ref.mBeanSetBusinessFeature != null) {
                JSONObject payload = new JSONObject();
                payload.put("v", 1);
                payload.put("app", truncate(content.appName, PAYLOAD_APP_MAX_LEN));
                payload.put("title", truncate(content.title, PAYLOAD_TITLE_MAX_LEN));
                payload.put("body", truncate(content.bodyFull, PAYLOAD_BODY_MAX_LEN));
                payload.put("when", content.whenMs);
                payload.put("pkg", pkg);
                ref.mBeanSetBusinessFeature.invoke(bean, payload.toString());
            }

            if (ACTIVE_IDS.size() > 128) {
                ACTIVE_IDS.clear();
            }
            ACTIVE_IDS.put(key, islandId);
            ref.mPostIslandDataBean.invoke(ref.proxyInstance, bean);
            Log.i(TAG, "[IslandNotice] posted id=" + islandId + " pkg=" + pkg
                    + " leftTpl=" + (content.capsuleLeft.isEmpty() ? LEFT_TEMPLATE_ICON : LEFT_TEMPLATE_ICON_TEXT)
                    + " autoHide=" + s.autoHide + " dur=" + s.durationSec
                    + " bigCard=" + s.bigCard + " lock=" + s.lockscreen);
        } catch (Throwable t) {
            Log.w(TAG, "[IslandNotice] post failed pkg=" + sbn.getPackageName(), t);
        }
    }

    private static void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) return;
        String key = sbn.getKey();
        if (key == null || key.isEmpty()) return;
        String islandId = ACTIVE_IDS.remove(key);
        if (islandId != null) {
            sendDelete(islandId);
            Log.i(TAG, "[IslandNotice] removed id=" + islandId + " pkg=" + sbn.getPackageName());
        }
    }

    private static void clearAllPostedIslandsAsync() {
        if (ACTIVE_IDS.isEmpty() || sysuiRef == null) return;
        Runnable task = () -> {
            List<String> ids = new ArrayList<>();
            for (Map.Entry<String, String> e : ACTIVE_IDS.entrySet()) {
                if (ACTIVE_IDS.remove(e.getKey(), e.getValue())) {
                    ids.add(e.getValue());
                }
            }
            for (String id : ids) {
                sendDelete(id);
            }
            if (!ids.isEmpty()) {
                Log.i(TAG, "[IslandNotice] cleared posted islands count=" + ids.size());
            }
        };
        Looper ml = Looper.getMainLooper();
        if (ml != null && Looper.myLooper() != ml) {
            new Handler(ml).post(task);
        } else {
            task.run();
        }
    }

    private static void sendDelete(String islandId) {
        SysuiReflect ref = sysuiRef;
        if (ref == null || islandId == null || islandId.isEmpty()) return;
        try {
            Object bean = ref.mBeanCreateDefault.invoke(null);
            ref.mBeanSetOperation.invoke(bean, OP_DELETE);
            ref.mBeanSetId.invoke(bean, islandId);
            ref.mPostIslandDataBean.invoke(ref.proxyInstance, bean);
        } catch (Throwable t) {
            Log.w(TAG, "[IslandNotice] sendDelete failed id=" + islandId, t);
        }
    }

    private static String buildIslandId(String sbnKey) {
        // 保持唯一且轻量，带固定自有前缀 fsx_noti_
        return ID_PREFIX + sbnKey;
    }

    // =========================================================================
    // 2. 通知内容提取（标题 / 正文 / 图标 / PendingIntent）
    // =========================================================================

    private static NoticeContent extractContent(Context ctx, StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        Bundle extras = n.extras;
        String pkg = sbn.getPackageName();
        String appName = resolveAppLabel(ctx, pkg);

        String title = "";
        String bodyFull = "";
        String bodySummary = "";

        if (extras != null) {
            title = cleanSingleLine(firstNonEmpty(
                    extras.getCharSequence(Notification.EXTRA_TITLE),
                    extras.getCharSequence(Notification.EXTRA_TITLE_BIG),
                    extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)));

            // 正文提取优先级：EXTRA_BIG_TEXT -> MessagingStyle 最新消息 -> EXTRA_TEXT_LINES -> EXTRA_TEXT -> EXTRA_SUB_TEXT
            CharSequence bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
            if (!TextUtils.isEmpty(bigText)) {
                bodyFull = cleanMultiLine(bigText);
                bodySummary = cleanSingleLine(bigText);
            }

            if (bodyFull.isEmpty()) {
                String[] msgPair = extractMessagingStyle(extras, title);
                if (msgPair != null) {
                    bodyFull = msgPair[0];
                    bodySummary = msgPair[1];
                }
            }

            if (bodyFull.isEmpty()) {
                CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
                if (lines != null && lines.length > 0) {
                    StringBuilder sb = new StringBuilder();
                    String lastLine = "";
                    int kept = 0;
                    for (CharSequence line : lines) {
                        String c = cleanSingleLine(line);
                        if (c.isEmpty()) continue;
                        lastLine = c;
                        if (kept < 5) {
                            if (sb.length() > 0) sb.append('\n');
                            sb.append(c);
                            kept++;
                        }
                    }
                    bodyFull = sb.toString();
                    bodySummary = lastLine;
                }
            }

            if (bodyFull.isEmpty()) {
                CharSequence text = extras.getCharSequence(Notification.EXTRA_TEXT);
                if (!TextUtils.isEmpty(text)) {
                    bodyFull = cleanMultiLine(text);
                    bodySummary = cleanSingleLine(text);
                }
            }

            if (bodyFull.isEmpty()) {
                CharSequence sub = extras.getCharSequence(Notification.EXTRA_SUB_TEXT);
                if (!TextUtils.isEmpty(sub)) {
                    bodyFull = cleanMultiLine(sub);
                    bodySummary = cleanSingleLine(sub);
                }
            }
        }

        String[] wings = allocateCapsuleWings(appName, pkg, title, bodySummary);
        long whenMs = n.when > 0 ? n.when : sbn.getPostTime();
        if (whenMs <= 0) whenMs = System.currentTimeMillis();
        return new NoticeContent(appName, title, bodyFull, wings[0], wings[1], whenMs);
    }

    /**
     * 均衡分配胶囊左右翼文案，避免全部文本挤在摄像头右侧导致左侧出现大片空白：
     * - 标题与正文俱全：左翼放「图标 + 标题（<=14 视觉宽）」，右翼放「去重后正文摘要（<=18 视觉宽）」；
     * - 仅有标题或仅有正文：优先左翼放「图标 + 应用名」、右翼放主文案；无可用应用名且主文案较长时按视觉宽度拆分为左右两段。
     */
    private static String[] allocateCapsuleWings(String appName, String pkg, String title, String bodySummary) {
        String cleanBody = stripLeadingTitle(bodySummary, title);
        if (!title.isEmpty() && !cleanBody.isEmpty()) {
            return new String[]{
                    truncateVisual(title, LEFT_VISUAL_MAX),
                    truncateVisual(cleanBody, RIGHT_VISUAL_MAX)
            };
        }

        String primary = !title.isEmpty() ? title : bodySummary;
        if (primary.isEmpty()) {
            return new String[]{"", ""};
        }

        boolean usableApp = !appName.isEmpty() && !appName.equals(primary) && !appName.equals(pkg);
        if (usableApp) {
            return new String[]{
                    truncateVisual(appName, LEFT_VISUAL_MAX),
                    truncateVisual(primary, RIGHT_VISUAL_MAX)
            };
        }

        if (visualWidth(primary) > 12) {
            return splitVisual(primary, LEFT_VISUAL_MAX, RIGHT_VISUAL_MAX);
        }
        return new String[]{"", truncateVisual(primary, RIGHT_VISUAL_MAX)};
    }

    private static String stripLeadingTitle(String body, String title) {
        if (body == null || body.isEmpty()) return "";
        if (title == null || title.isEmpty() || !body.startsWith(title)) return body;
        int idx = title.length();
        if (idx >= body.length()) return "";
        char next = body.charAt(idx);
        if (next != ':' && next != '：' && next != '-' && next != '·' && !Character.isWhitespace(next)) {
            return body;
        }
        while (idx < body.length()) {
            char c = body.charAt(idx);
            if (c == ':' || c == '：' || c == '-' || c == '·' || Character.isWhitespace(c)) {
                idx++;
            } else {
                break;
            }
        }
        return idx < body.length() ? body.substring(idx).trim() : "";
    }

    private static int charVisualWidth(int codePoint) {
        return codePoint <= 0x7F ? 1 : 2;
    }

    private static int visualWidth(String s) {
        if (s == null || s.isEmpty()) return 0;
        int w = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            w += charVisualWidth(cp);
            i += Character.charCount(cp);
        }
        return w;
    }

    private static String truncateVisual(String s, int maxUnits) {
        if (s == null || s.isEmpty()) return "";
        if (visualWidth(s) <= maxUnits) return s;
        int limit = Math.max(2, maxUnits - 2);
        int w = 0;
        int end = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int cw = charVisualWidth(cp);
            if (w + cw > limit) break;
            w += cw;
            i += Character.charCount(cp);
            end = i;
        }
        String head = s.substring(0, end).trim();
        return head.isEmpty() ? s.substring(0, Math.min(1, s.length())) : head + "…";
    }

    private static String[] splitVisual(String s, int leftMax, int rightMax) {
        int total = visualWidth(s);
        int targetLeft = Math.min(leftMax, Math.max(6, (total - 2) / 2));
        int w = 0;
        int splitIdx = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int cw = charVisualWidth(cp);
            if (w + cw > targetLeft) break;
            w += cw;
            i += Character.charCount(cp);
            splitIdx = i;
        }
        if (splitIdx <= 0 || splitIdx >= s.length()) {
            return new String[]{"", truncateVisual(s, rightMax)};
        }
        String left = s.substring(0, splitIdx).trim();
        String right = s.substring(splitIdx).trim();
        if (right.isEmpty()) {
            return new String[]{"", truncateVisual(left, rightMax)};
        }
        return new String[]{truncateVisual(left, leftMax), truncateVisual(right, rightMax)};
    }

    /** 返回 [fullMultiLine, latestSingleLine]；无消息返回 null。 */
    private static String[] extractMessagingStyle(Bundle extras, String title) {
        Parcelable[] raw = getMessagesArray(extras);
        if (raw == null || raw.length == 0) return null;
        List<String> formatted = new ArrayList<>();
        for (Parcelable p : raw) {
            if (!(p instanceof Bundle)) continue;
            Bundle mb = (Bundle) p;
            String text = cleanSingleLine(mb.getCharSequence("text"));
            if (text.isEmpty()) continue;
            String sender = "";
            Person person = getSenderPerson(mb);
            if (person != null && person.getName() != null) {
                sender = cleanSingleLine(person.getName());
            }
            if (sender.isEmpty()) {
                sender = cleanSingleLine(mb.getCharSequence("sender"));
            }
            if (!sender.isEmpty() && !sender.equals(title)) {
                formatted.add(sender + ": " + text);
            } else {
                formatted.add(text);
            }
        }
        if (formatted.isEmpty()) return null;
        String latest = formatted.get(formatted.size() - 1);
        int start = Math.max(0, formatted.size() - 3);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < formatted.size(); i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(formatted.get(i));
        }
        return new String[]{sb.toString(), latest};
    }

    @SuppressWarnings("deprecation")
    private static Parcelable[] getMessagesArray(Bundle extras) {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                return extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
            }
            return extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static Person getSenderPerson(Bundle msgBundle) {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                return msgBundle.getParcelable("sender_person", Person.class);
            }
            Parcelable p = msgBundle.getParcelable("sender_person");
            return p instanceof Person ? (Person) p : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static PendingIntent resolveClickIntent(Context ctx, StatusBarNotification sbn, String islandId) {
        PendingIntent pi = sbn.getNotification().contentIntent;
        if (pi != null) return pi;
        try {
            String pkg = sbn.getPackageName();
            if (pkg == null || pkg.isEmpty()) return null;
            Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch == null) return null;
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
            int reqCode = islandId.hashCode();
            UserHandle user = sbn.getUser();
            if (user != null) {
                if (!getActivityAsUserResolved) {
                    getActivityAsUserResolved = true;
                    mGetActivityAsUser = findMethod(PendingIntent.class, "getActivityAsUser",
                            Context.class, int.class, Intent.class, int.class, Bundle.class, UserHandle.class);
                }
                if (mGetActivityAsUser != null) {
                    Object res = mGetActivityAsUser.invoke(null, ctx, reqCode, launch, flags, null, user);
                    if (res instanceof PendingIntent) return (PendingIntent) res;
                }
            }
            return PendingIntent.getActivity(ctx, reqCode, launch, flags);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Icon extractSafeIcon(Context ctx, StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        String pkg = sbn.getPackageName();

        // 1. 优先 largeIcon（如聊天头像），统一缩放至 <= 96px 位图，杜绝 Binder 过大异常
        Icon large = n.getLargeIcon();
        if (large != null) {
            Icon bounded = toBoundedBitmapIcon(ctx, large);
            if (bounded != null) return bounded;
        }

        // 2. 应用全彩图标（深浅色液态玻璃与原版黑底均清晰辨识）
        if (pkg != null && !pkg.isEmpty()) {
            Icon cached = APP_ICON_CACHE.get(pkg);
            if (cached != null) return cached;
            try {
                Drawable d = ctx.getPackageManager().getApplicationIcon(pkg);
                Bitmap bmp = drawableToBitmap(d, ICON_MAX_PX);
                if (bmp != null) {
                    Icon icon = Icon.createWithBitmap(bmp);
                    if (APP_ICON_CACHE.size() > 128) APP_ICON_CACHE.clear();
                    APP_ICON_CACHE.put(pkg, icon);
                    return icon;
                }
            } catch (Throwable ignored) {
            }
        }

        // 3. 兜底通知 smallIcon
        Icon small = n.getSmallIcon();
        if (small != null) {
            Icon bounded = toBoundedBitmapIcon(ctx, small);
            return bounded != null ? bounded : small;
        }
        return null;
    }

    private static Icon toBoundedBitmapIcon(Context ctx, Icon src) {
        try {
            Drawable d = src.loadDrawable(ctx);
            if (d == null) return null;
            Bitmap bmp = drawableToBitmap(d, ICON_MAX_PX);
            return bmp == null ? null : Icon.createWithBitmap(bmp);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap drawableToBitmap(Drawable d, int maxSize) {
        if (d == null) return null;
        if (d instanceof BitmapDrawable) {
            Bitmap b = ((BitmapDrawable) d).getBitmap();
            if (b != null && !b.isRecycled()) {
                int bw = b.getWidth();
                int bh = b.getHeight();
                if (bw > 0 && bh > 0 && bw <= maxSize && bh <= maxSize) {
                    return b.copy(Bitmap.Config.ARGB_8888, false);
                }
            }
        }
        int iw = d.getIntrinsicWidth();
        int ih = d.getIntrinsicHeight();
        int w = iw > 0 ? Math.min(iw, maxSize) : maxSize;
        int h = ih > 0 ? Math.min(ih, maxSize) : maxSize;
        if (iw > maxSize || ih > maxSize) {
            float scale = Math.min((float) maxSize / iw, (float) maxSize / ih);
            w = Math.max(1, Math.round(iw * scale));
            h = Math.max(1, Math.round(ih * scale));
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        d.setBounds(0, 0, w, h);
        d.draw(c);
        return out;
    }

    private static String resolveAppLabel(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return "";
        String cached = APP_LABEL_CACHE.get(pkg);
        if (cached != null) return cached;
        String label = pkg;
        if (ctx != null) {
            try {
                PackageManager pm = ctx.getPackageManager();
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                CharSequence cs = pm.getApplicationLabel(ai);
                if (!TextUtils.isEmpty(cs)) {
                    label = cs.toString().trim();
                }
            } catch (Throwable ignored) {
            }
        }
        if (APP_LABEL_CACHE.size() > 256) APP_LABEL_CACHE.clear();
        APP_LABEL_CACHE.put(pkg, label);
        return label;
    }

    // =========================================================================
    // 3. com.vivo.systemuiplugin:island 进程大卡展开支持（仅限 fsx_noti_ 前缀）
    // =========================================================================

    static void installIsland(XposedModule module, ClassLoader cl) {
        if (module == null || cl == null) return;
        synchronized (HOOKED_ISLAND) {
            if (!HOOKED_ISLAND.add(cl)) return;
        }
        try {
            islandRef = new IslandReflect(cl);
        } catch (Throwable t) {
            warn(module, "[IslandNotice] island reflect init failed", t);
            return;
        }

        // Hook 3a: IslandUtils.isClickable(AtomIslandsBean) — 主胶囊点击允许展开大卡
        try {
            Class<?> cUtils = Class.forName(CLS_ISLAND_UTILS, false, cl);
            Class<?> cBean = Class.forName(CLS_ATOM_BEAN, false, cl);
            Method mClickable = findMethod(cUtils, "isClickable", cBean);
            if (mClickable != null) {
                module.hook(mClickable).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    try {
                        Object bean = chain.getArg(0);
                        if (isOurAtomBean(bean) && getBeanIslandClick(bean) == 0) {
                            return Boolean.TRUE;
                        }
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                info(module, "[IslandNotice] hook installed [island]: " + CLS_ISLAND_UTILS + ".isClickable");
            } else {
                warn(module, "[IslandNotice] method not found: IslandUtils.isClickable", null);
            }
        } catch (Throwable t) {
            warn(module, "[IslandNotice] hook IslandUtils.isClickable failed", t);
        }

        // Hook 3b: AtomSideIslandTemplate 点击 — 副胶囊点击也允许展开大卡
        try {
            Class<?> cSide = Class.forName(CLS_SIDE_TEMPLATE, false, cl);
            final Field fSideBean = findField(cSide, "mAtomIslandSideBean");
            Method mSideClick = findMethod(cSide, "lambda$onFinishInflate$0", View.class);
            if (mSideClick == null) {
                for (Method m : cSide.getDeclaredMethods()) {
                    if (m.getParameterCount() == 1
                            && m.getParameterTypes()[0] == View.class
                            && m.getName().contains("onFinishInflate")) {
                        m.setAccessible(true);
                        mSideClick = m;
                        break;
                    }
                }
            }
            if (mSideClick != null && fSideBean != null) {
                module.hook(mSideClick).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    try {
                        Object self = chain.getThisObject();
                        Object sideBean = self == null ? null : fSideBean.get(self);
                        if (isOurAtomBean(sideBean) && getBeanIslandClick(sideBean) == 0) {
                            invokeHandleIslandClickEvent(5);
                            return null;
                        }
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                info(module, "[IslandNotice] hook installed [island]: " + CLS_SIDE_TEMPLATE + "." + mSideClick.getName());
            } else {
                warn(module, "[IslandNotice] side click method/field not found", null);
            }
        } catch (Throwable t) {
            warn(module, "[IslandNotice] hook AtomSideIslandTemplate failed", t);
        }

        // Hook 3c: NewSuperXLoader.generateCardView(CapsuleContentView, AtomIslandsBean) — 渲染详情大卡
        try {
            Class<?> cLoader = Class.forName(CLS_NEW_SUPERX_LOADER, false, cl);
            Class<?> cCap = Class.forName(CLS_CAPSULE_CONTENT_VIEW, false, cl);
            Class<?> cBean = Class.forName(CLS_ATOM_BEAN, false, cl);
            Method mGenCard = findMethod(cLoader, "generateCardView", cCap, cBean);
            if (mGenCard != null) {
                module.hook(mGenCard).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    try {
                        Object cap = chain.getArg(0);
                        Object bean = chain.getArg(1);
                        if (isOurAtomBean(bean)) {
                            if (cap instanceof View) {
                                renderBigCard((View) cap, bean);
                            }
                            return null;
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "[IslandNotice] renderBigCard failed", t);
                        return null;
                    }
                    return chain.proceed();
                });
                info(module, "[IslandNotice] hook installed [island]: " + CLS_NEW_SUPERX_LOADER + ".generateCardView");
            } else {
                warn(module, "[IslandNotice] method not found: NewSuperXLoader.generateCardView", null);
            }
        } catch (Throwable t) {
            warn(module, "[IslandNotice] hook NewSuperXLoader.generateCardView failed", t);
        }
    }

    private static boolean isOurAtomBean(Object bean) {
        IslandReflect ref = islandRef;
        if (ref == null || bean == null) return false;
        try {
            Object id = ref.mBeanGetId.invoke(bean);
            return id instanceof String && ((String) id).startsWith(ID_PREFIX);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int getBeanIslandClick(Object bean) {
        IslandReflect ref = islandRef;
        if (ref == null || bean == null) return -1;
        try {
            Object v = ref.mBeanGetIslandClick.invoke(bean);
            return v instanceof Integer ? (Integer) v : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static void renderBigCard(View capsuleContentView, Object bean) throws Throwable {
        IslandReflect ref = islandRef;
        if (ref == null || capsuleContentView == null || bean == null) return;

        Context ctx = capsuleContentView.getContext();
        String id = String.valueOf(ref.mBeanGetId.invoke(bean));
        String pkg = "";
        String appName = "";
        String title = "";
        String body = "";
        long whenMs = 0L;

        if (ref.mBeanGetSourcePkg != null) {
            Object p = ref.mBeanGetSourcePkg.invoke(bean);
            if (p instanceof String) pkg = (String) p;
        }
        if (ref.mBeanGetTimestamp != null) {
            Object ts = ref.mBeanGetTimestamp.invoke(bean);
            if (ts instanceof Long) whenMs = (Long) ts;
        }

        // 解析跨进程 JSON 详情
        if (ref.mBeanGetBusinessFeature != null) {
            Object raw = ref.mBeanGetBusinessFeature.invoke(bean);
            if (raw instanceof String && !((String) raw).isEmpty()) {
                try {
                    JSONObject obj = new JSONObject((String) raw);
                    appName = obj.optString("app", "");
                    title = obj.optString("title", "");
                    body = obj.optString("body", "");
                    long w = obj.optLong("when", 0L);
                    if (w > 0L) whenMs = w;
                    String p = obj.optString("pkg", "");
                    if (!p.isEmpty()) pkg = p;
                } catch (Throwable ignored) {
                }
            }
        }

        if (title.isEmpty() && body.isEmpty() && ref.mBeanGetRightContent != null) {
            Object rc = ref.mBeanGetRightContent.invoke(bean);
            if (rc != null) title = rc.toString();
        }
        if (appName.isEmpty()) {
            appName = resolveAppLabel(ctx, pkg);
        }

        Icon leftIcon = null;
        Object iconObj = ref.mBeanGetLeftIcon.invoke(bean);
        if (iconObj instanceof Icon) {
            leftIcon = (Icon) iconObj;
        }

        PendingIntent clickPi = null;
        Object piObj = ref.mBeanGetClickResp.invoke(bean);
        if (piObj instanceof PendingIntent) {
            clickPi = (PendingIntent) piObj;
        }

        View card = buildBigCardView(ctx, leftIcon, appName, title, body, whenMs, clickPi);
        ref.mCapsuleSetContentView.invoke(capsuleContentView, card);
        Log.i(TAG, "[IslandNotice] renderBigCard id=" + id + " pkg=" + pkg
                + " hasTitle=" + !title.isEmpty() + " hasBody=" + !body.isEmpty());
    }

    /**
     * 构建原生轻量通知详情大卡。
     * - 根背景完全透明，透出 DynamicCapsuleContainer 自身的液态玻璃 / 原版黑底圆角容器；
     * - 全部 TextView 使用白色系文字，原版黑底 & 深色玻璃清晰可读，浅色玻璃下由 ModuleEntry.updateTextInvert 自动反色为深色文字；
     * - 图标 ImageView 不设 iv_menu_item ID，保持全彩不被反色。
     */
    private static View buildBigCardView(
            Context ctx,
            Icon icon,
            String appName,
            String title,
            String body,
            long whenMs,
            PendingIntent clickPi) {
        float density = ctx.getResources().getDisplayMetrics().density;
        int padH = Math.round(18f * density);
        int padTop = Math.round(15f * density);
        int padBottom = Math.round(16f * density);
        int iconSize = Math.round(44f * density);
        int iconRadius = Math.round(11f * density);
        int iconGap = Math.round(13f * density);

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.TOP);
        root.setBackgroundColor(Color.TRANSPARENT);
        root.setPadding(padH, padTop, padH, padBottom);
        root.setMinimumHeight(Math.round(84f * density));
        root.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.setClickable(true);
        root.setFocusable(true);

        // 左侧应用/头像图标
        if (icon != null) {
            ImageView iv = new ImageView(ctx);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageIcon(icon);
            iv.setClipToOutline(true);
            iv.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), iconRadius);
                }
            });
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(iconSize, iconSize);
            ilp.setMarginEnd(iconGap);
            ilp.topMargin = Math.round(2f * density);
            root.addView(iv, ilp);
        }

        // 右侧文本区
        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        root.addView(textCol, clp);

        // 顶行：应用名 + 时间
        LinearLayout metaRow = new LinearLayout(ctx);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        textCol.addView(metaRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tvApp = new TextView(ctx);
        tvApp.setText(appName);
        tvApp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tvApp.setTextColor(Color.argb(175, 255, 255, 255));
        tvApp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tvApp.setSingleLine(true);
        tvApp.setEllipsize(TextUtils.TruncateAt.END);
        metaRow.addView(tvApp, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String timeStr = formatTime(whenMs);
        if (!timeStr.isEmpty()) {
            TextView tvTime = new TextView(ctx);
            tvTime.setText(timeStr);
            tvTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            tvTime.setTextColor(Color.argb(145, 255, 255, 255));
            tvTime.setSingleLine(true);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.setMarginStart(Math.round(8f * density));
            metaRow.addView(tvTime, tlp);
        }

        // 标题
        if (!title.isEmpty()) {
            TextView tvTitle = new TextView(ctx);
            tvTitle.setText(title);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            tvTitle.setTextColor(Color.WHITE);
            tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tvTitle.setMaxLines(2);
            tvTitle.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            titleLp.topMargin = Math.round(3f * density);
            textCol.addView(tvTitle, titleLp);
        }

        // 正文（支持多行）
        if (!body.isEmpty()) {
            TextView tvBody = new TextView(ctx);
            tvBody.setText(body);
            tvBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tvBody.setTextColor(Color.argb(220, 255, 255, 255));
            tvBody.setMaxLines(5);
            tvBody.setEllipsize(TextUtils.TruncateAt.END);
            tvBody.setLineSpacing(2f * density, 1f);
            LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bodyLp.topMargin = Math.round(3f * density);
            textCol.addView(tvBody, bodyLp);
        }

        final PendingIntent targetPi = clickPi;
        root.setOnClickListener(v -> onBigCardClicked(v.getContext(), targetPi));
        return root;
    }

    private static void onBigCardClicked(Context ctx, PendingIntent pi) {
        IslandReflect ref = islandRef;
        if (ref == null) return;
        try {
            if (pi != null) {
                if (ref.mBigCardGetInstance != null && ref.mBigCardStartPendingIntent != null) {
                    Object inst = ref.mBigCardGetInstance.invoke(null);
                    if (inst != null) {
                        ref.mBigCardStartPendingIntent.invoke(inst, pi);
                        return;
                    }
                }
                if (ref.mIslandUtilsStartPendingIntent != null) {
                    ref.mIslandUtilsStartPendingIntent.invoke(null, ctx, pi);
                }
            }
            invokeHandleIslandClickEvent(7);
        } catch (Throwable t) {
            Log.w(TAG, "[IslandNotice] big card click failed", t);
            invokeHandleIslandClickEvent(4);
        }
    }

    private static void invokeHandleIslandClickEvent(int event) {
        IslandReflect ref = islandRef;
        if (ref == null || ref.mDataCtrlGetInstance == null || ref.mDataCtrlHandleClick == null) return;
        try {
            Object ctrl = ref.mDataCtrlGetInstance.invoke(null);
            if (ctrl != null) {
                ref.mDataCtrlHandleClick.invoke(ctrl, event);
            }
        } catch (Throwable t) {
            Log.w(TAG, "[IslandNotice] handleIslandClickEvent(" + event + ") failed", t);
        }
    }

    // =========================================================================
    // 4. 通用工具方法
    // =========================================================================

    private static volatile Context cachedAppContext;

    private static int resolveUserId(StatusBarNotification sbn) {
        UserHandle user = sbn.getUser();
        if (user == null) return 0;
        try {
            if (!userGetIdentifierResolved) {
                userGetIdentifierResolved = true;
                mUserGetIdentifier = findMethod(UserHandle.class, "getIdentifier");
            }
            if (mUserGetIdentifier != null) {
                Object v = mUserGetIdentifier.invoke(user);
                if (v instanceof Integer) return (Integer) v;
            }
        } catch (Throwable ignored) {
        }
        return user.hashCode();
    }

    private static Context currentContext() {
        Context c = cachedAppContext;
        if (c != null) return c;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method m = at.getDeclaredMethod("currentApplication");
            Object app = m.invoke(null);
            if (app instanceof Application) {
                cachedAppContext = (Application) app;
                return (Application) app;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isKeyguardLocked() {
        try {
            Context ctx = currentContext();
            if (ctx == null) return false;
            KeyguardManager km = ctx.getSystemService(KeyguardManager.class);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static CharSequence firstNonEmpty(CharSequence... vals) {
        for (CharSequence c : vals) {
            if (!TextUtils.isEmpty(c)) return c;
        }
        return "";
    }

    private static String cleanSingleLine(CharSequence cs) {
        if (cs == null) return "";
        String s = cs.toString().replace('\r', ' ').replace('\n', ' ').trim();
        return s.replaceAll("\\s{2,}", " ");
    }

    private static String cleanMultiLine(CharSequence cs) {
        if (cs == null) return "";
        String[] lines = cs.toString().replace("\r\n", "\n").replace('\r', '\n').split("\n");
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(trimmed);
        }
        return sb.toString();
    }

    private static String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) return s == null ? "" : s;
        return s.substring(0, Math.max(0, maxLen - 1)) + "…";
    }

    private static String formatTime(long whenMs) {
        if (whenMs <= 0L) return "";
        try {
            return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(whenMs));
        } catch (Throwable ignored) {
            return "";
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

    private static Method requireMethod(Class<?> c, String name, Class<?>... types) throws NoSuchMethodException {
        Method m = findMethod(c, name, types);
        if (m == null) {
            throw new NoSuchMethodException(c.getName() + "." + name);
        }
        return m;
    }

    private static void info(XposedModule module, String msg) {
        Log.i(TAG, msg);
        try {
            module.log(Log.INFO, TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    private static void warn(XposedModule module, String msg, Throwable t) {
        Log.w(TAG, msg, t);
        try {
            if (t == null) module.log(Log.WARN, TAG, msg);
            else module.log(Log.WARN, TAG, msg, t);
        } catch (Throwable ignored) {
        }
    }
}
