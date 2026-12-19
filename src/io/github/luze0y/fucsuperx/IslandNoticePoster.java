package io.github.luze0y.fucsuperx;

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

import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;
import io.github.luze0y.fucsuperx.IslandNoticeConfig.CardItem;
import io.github.luze0y.fucsuperx.IslandNoticeConfig.GroupPayload;
import io.github.luze0y.fucsuperx.IslandNoticeConfig.Snapshot;

/**
 * 普通通知上原子岛：com.android.systemui 插件 ClassLoader 侧发送层。
 *
 * 职责：
 * 1. Hook PluginNotificationListenerImpl.onNotificationPosted / onNotificationRemoved：
 *    过滤普通通知、维护多条活跃队列与独立定时自动收回，组装单一 fsx_noti_group
 *    IslandDataBean 并通过 IslandServiceProxy.postIslandDataBean 发岛/删岛；
 * 2. Hook VivoSuperXNotificationPolicy.shouldHeadsUp：开启替代悬浮通知时返回 -1 杜绝双弹；
 * 3. 监听 IslandNoticeConfig 配置变更：关闭总开关时立即撤销已发胶囊，参数变更时同步刷新队列。
 *
 * 严禁引用任何 android.view / android.widget 或 :island 大卡渲染类。
 */
final class IslandNoticePoster {
    private static final String TAG = IslandNoticeConfig.TAG;

    private static final int MAX_ACTIVE_QUEUE = 32;
    /** Android 16 Notification.FLAG_PROMOTED_ONGOING (1 << 18 = 0x40000). */
    private static final int FLAG_PROMOTED_ONGOING = 0x00040000;

    private static final String BUSINESS_NEW_SUPER_X = "BUSINESS_NEW_SUPER_X";
    private static final int ATOM_ISLAND_COMBINATION = 2;
    private static final int OP_POST = 0;
    private static final int OP_DELETE = 2;

    private static final int LEFT_VISUAL_MAX = 14;      // 单通知左翼：约 7 汉字或 14 英文
    private static final int LEFT_DUAL_VISUAL_MAX = 8;  // 2 条合并左翼（双图标旁）：约 4 汉字或 8 英文
    private static final int RIGHT_VISUAL_MAX = 18;     // 右翼：约 9 汉字或 18 英文

    // 插件侧精确类名（已核验 SystemUIPlugin 17.0.8.42）
    private static final String CLS_NOTI_LISTENER = "com.vivo.systemuiplugin.systemui.statusbar.notification.PluginNotificationListenerImpl";
    private static final String CLS_HU_POLICY = "com.vivo.systemuiplugin.notification.superx.policy.VivoSuperXNotificationPolicy";
    private static final String CLS_ISLAND_PROXY = "com.vivo.systemuiplugin.systemui.islands.IslandServiceProxy";
    private static final String CLS_ISLAND_DATA_BEAN = "com.vivo.island.bean.IslandDataBean";
    private static final String CLS_LEFT_BEAN = "com.vivo.island.bean.LeftIslandBean";
    private static final String CLS_RIGHT_BEAN = "com.vivo.island.bean.RightIslandBean";
    private static final String CLS_SUPERX_UTILS = "com.vivo.notification.template.v2.SuperXUtils";
    private static final String CLS_SUPERX_TPL_UTILS = "com.vivo.notification.template.v2.SuperXTemplateUtils";

    private static final class NoticeContent {
        final String appName;
        final String title;
        final String bodyFull;
        final String bodySummary;
        final String capsuleLeft;
        final String capsuleRight;
        final long whenMs;

        NoticeContent(String appName, String title, String bodyFull, String bodySummary,
                      String capsuleLeft, String capsuleRight, long whenMs) {
            this.appName = appName;
            this.title = title;
            this.bodyFull = bodyFull;
            this.bodySummary = bodySummary;
            this.capsuleLeft = capsuleLeft;
            this.capsuleRight = capsuleRight;
            this.whenMs = whenMs;
        }
    }

    private static final class ActiveNotice {
        final String key;
        final String pkg;
        final int userId;
        final NoticeContent content;
        final Icon icon;
        final PendingIntent clickPi;
        final long expireAtMs;

        ActiveNotice(String key, String pkg, int userId, NoticeContent content,
                     Icon icon, PendingIntent clickPi, long expireAtMs) {
            this.key = key;
            this.pkg = pkg;
            this.userId = userId;
            this.content = content;
            this.icon = icon;
            this.clickPi = clickPi;
            this.expireAtMs = expireAtMs;
        }

        ActiveNotice withExpireAt(long newExpireAtMs) {
            return new ActiveNotice(key, pkg, userId, content, icon, clickPi, newExpireAtMs);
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
        final Method mRightSetIcon;
        final Method mRightSetButtonClickResp;

        final Method mIsSuperX;
        final Method mShouldLiveConvert;
        final Method mIsLiveNoti;

        SysuiReflect(ClassLoader cl) throws Throwable {
            Class<?> cProxy = Class.forName(CLS_ISLAND_PROXY, false, cl);
            Class<?> cBean = Class.forName(CLS_ISLAND_DATA_BEAN, false, cl);
            Class<?> cLeft = Class.forName(CLS_LEFT_BEAN, false, cl);
            Class<?> cRight = Class.forName(CLS_RIGHT_BEAN, false, cl);

            Field fInst = IslandNoticeConfig.findField(cProxy, "INSTANCE");
            if (fInst == null) throw new NoSuchFieldException("IslandServiceProxy.INSTANCE");
            proxyInstance = fInst.get(null);
            mPostIslandDataBean = IslandNoticeConfig.requireMethod(cProxy, "postIslandDataBean", cBean);

            mBeanCreateDefault = IslandNoticeConfig.requireMethod(cBean, "createDefaultModel");
            mBeanSetOperation = IslandNoticeConfig.requireMethod(cBean, "setOperation", int.class);
            mBeanSetId = IslandNoticeConfig.requireMethod(cBean, "setId", String.class);
            mBeanSetBusinessKey = IslandNoticeConfig.requireMethod(cBean, "setBusinessKey", String.class);
            mBeanSetAtomIslandsType = IslandNoticeConfig.requireMethod(cBean, "setAtomIslandsType", int.class);
            mBeanSetPriority = IslandNoticeConfig.requireMethod(cBean, "setPriority", int.class);
            mBeanSetScrollRemove = IslandNoticeConfig.requireMethod(cBean, "setScrollRemove", boolean.class);
            mBeanSetSourcePkg = IslandNoticeConfig.requireMethod(cBean, "setSourcePackageName", String.class);
            mBeanSetLandingInfo = IslandNoticeConfig.findMethod(cBean, "setLandingInfo", String.class);
            mBeanSetIslandClick = IslandNoticeConfig.requireMethod(cBean, "setIslandClick", int.class);
            mBeanSetClickResp = IslandNoticeConfig.requireMethod(cBean, "setClickIslandResp", PendingIntent.class);
            mBeanSetLeftIsland = IslandNoticeConfig.requireMethod(cBean, "setLeftIsland", cLeft);
            mBeanSetRightIsland = IslandNoticeConfig.requireMethod(cBean, "setRightIsland", cRight);
            mBeanSetShowTime = IslandNoticeConfig.requireMethod(cBean, "setShowTime", int.class);
            mBeanSetTimeout = IslandNoticeConfig.requireMethod(cBean, "setTimeout", long.class);
            mBeanSetUserId = IslandNoticeConfig.requireMethod(cBean, "setUserId", int.class);
            mBeanSetSupportKeyguardShow = IslandNoticeConfig.requireMethod(cBean, "setSupportKeyguardShow", boolean.class);
            mBeanSetBusinessFeature = IslandNoticeConfig.findMethod(cBean, "setBusinessFeature", String.class);
            mBeanSetTimestamp = IslandNoticeConfig.findMethod(cBean, "setTimestamp", long.class);
            mBeanSetSupportNewNode = IslandNoticeConfig.findMethod(cBean, "setSupportNewNode", boolean.class);
            mBeanSetNewNode = IslandNoticeConfig.findMethod(cBean, "setNewNode", int.class);
            mBeanSetDependExposure = IslandNoticeConfig.findMethod(cBean, "setDependExposure", boolean.class);

            mLeftCreate = IslandNoticeConfig.requireMethod(cLeft, "createLeftIslandBeanModel");
            mLeftSetTemplate = IslandNoticeConfig.requireMethod(cLeft, "setLeftTemplate", int.class);
            mLeftSetIcon = IslandNoticeConfig.requireMethod(cLeft, "setLeftIcon", Icon.class);
            mLeftSetContent = IslandNoticeConfig.requireMethod(cLeft, "setLeftContent", CharSequence.class);

            mRightCreate = IslandNoticeConfig.requireMethod(cRight, "createRightIslandBeanModel");
            mRightSetTemplate = IslandNoticeConfig.requireMethod(cRight, "setRightTemplate", int.class);
            mRightSetContent = IslandNoticeConfig.requireMethod(cRight, "setRightContent", CharSequence.class);
            mRightSetIcon = IslandNoticeConfig.findMethod(cRight, "setRightIcon", Icon.class);
            mRightSetButtonClickResp = IslandNoticeConfig.findMethod(cRight, "setRightButtonClickResp", PendingIntent.class);

            Method isSuperX = null, shouldLive = null, isLive = null;
            try {
                Class<?> cSx = Class.forName(CLS_SUPERX_UTILS, false, cl);
                isSuperX = IslandNoticeConfig.findMethod(cSx, "isSuperXNotification", StatusBarNotification.class);
                shouldLive = IslandNoticeConfig.findMethod(cSx, "shouldLiveUpdateConvertToIsland", StatusBarNotification.class);
            } catch (Throwable ignored) {
            }
            try {
                Class<?> cTpl = Class.forName(CLS_SUPERX_TPL_UTILS, false, cl);
                isLive = IslandNoticeConfig.findMethod(cTpl, "isLiveNotification", StatusBarNotification.class);
            } catch (Throwable ignored) {
            }
            mIsSuperX = isSuperX;
            mShouldLiveConvert = shouldLive;
            mIsLiveNoti = isLive;
        }
    }

    private static final AtomicBoolean LISTENER_REGISTERED = new AtomicBoolean(false);
    private static final AtomicInteger NODE_SEQ = new AtomicInteger(1);
    private static final Set<ClassLoader> HOOKED_SYSUI = Collections.newSetFromMap(new WeakHashMap<>());

    private static volatile SysuiReflect sysuiRef;
    private static volatile Method mGetActivityAsUser;
    private static volatile boolean getActivityAsUserResolved;
    private static volatile Method mUserGetIdentifier;
    private static volatile boolean userGetIdentifierResolved;
    private static volatile Context cachedAppContext;

    /** 有序活跃普通通知队列（插入/更新移至尾部，按最新优先合并为单个 fsx_noti_group 胶囊）。 */
    private static final Object QUEUE_LOCK = new Object();
    private static final LinkedHashMap<String, ActiveNotice> ACTIVE_QUEUE = new LinkedHashMap<>();
    private static boolean groupPosted;
    private static int currentNodeSeq = 1;
    private static volatile Handler mainHandler;
    private static final Runnable EXPIRE_RUNNABLE = IslandNoticePoster::onExpiryTick;

    private static final ConcurrentHashMap<String, String> APP_LABEL_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Icon> APP_ICON_CACHE = new ConcurrentHashMap<>();

    private IslandNoticePoster() {
    }

    /** 安装 com.android.systemui 插件 ClassLoader 侧 Hook（监听通知 + 抑制原生悬浮通知）。 */
    static void install(XposedModule module, ClassLoader cl) {
        if (module == null || cl == null) return;
        synchronized (HOOKED_SYSUI) {
            if (!HOOKED_SYSUI.add(cl)) return;
        }
        try {
            IslandNoticeConfig.init();
            if (LISTENER_REGISTERED.compareAndSet(false, true)) {
                IslandNoticeConfig.addListener(IslandNoticePoster::onConfigChanged);
            }
            sysuiRef = new SysuiReflect(cl);
        } catch (Throwable t) {
            synchronized (HOOKED_SYSUI) {
                HOOKED_SYSUI.remove(cl);
            }
            warn(module, "[IslandNotice] sysui reflect init failed", t);
            return;
        }

        // Hook 1: PluginNotificationListenerImpl.onNotificationPosted & onNotificationRemoved
        try {
            Class<?> cListener = Class.forName(CLS_NOTI_LISTENER, false, cl);
            Method mPosted = IslandNoticeConfig.findMethod(cListener, "onNotificationPosted",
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

            Method mRemoved = IslandNoticeConfig.findMethod(cListener, "onNotificationRemoved",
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

        // Hook 2: VivoSuperXNotificationPolicy.shouldHeadsUp（抑制原生悬浮通知，避免双弹）
        try {
            Class<?> cPolicy = Class.forName(CLS_HU_POLICY, false, cl);
            Method mHeadsUp = IslandNoticeConfig.findMethod(cPolicy, "shouldHeadsUp", StatusBarNotification.class);
            if (mHeadsUp != null) {
                module.hook(mHeadsUp).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    try {
                        Snapshot s = IslandNoticeConfig.current();
                        if (s.on && s.suppressHu) {
                            Object a0 = chain.getArg(0);
                            if (a0 instanceof StatusBarNotification) {
                                StatusBarNotification sbn = (StatusBarNotification) a0;
                                int uid = resolveUserId(sbn);
                                if ((s.lockscreen || !isKeyguardLocked())
                                        && !isAppVisibleInForeground(currentContext(), sbn.getPackageName(), uid)
                                        && shouldHandleNotification(sbn, null, s)) {
                                    Log.i(TAG, "[IslandNotice] suppressHeadsUp pkg=" + sbn.getPackageName()
                                            + " u=" + uid + " key=" + sbn.getKey());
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

    private static void onConfigChanged(Snapshot prev, Snapshot next) {
        if (prev.on && !next.on) {
            clearAllPostedIslandsAsync();
        } else if (next.on) {
            boolean prioChanged = !prev.priorityMode.equals(next.priorityMode);
            if (prev.autoHide != next.autoHide
                    || prev.durationSec != next.durationSec
                    || prev.bigCard != next.bigCard
                    || prev.lockscreen != next.lockscreen
                    || prioChanged) {
                refreshActiveQueueOnConfigChangeAsync(next, prioChanged);
            }
        }
    }

    // =========================================================================
    // 1. 通知过滤与队列同步
    // =========================================================================

    private static boolean shouldHandleNotification(
            StatusBarNotification sbn,
            NotificationListenerService.RankingMap rankingMap,
            Snapshot s) {
        if (!s.on || sbn == null) return false;
        Notification n = sbn.getNotification();
        if (n == null) return false;

        String pkg = sbn.getPackageName();
        if (IslandNoticeConfig.isIgnoredSystemPkg(pkg)) return false;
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
        Snapshot s = IslandNoticeConfig.current();
        String key = sbn.getKey();
        if (key == null || key.isEmpty()) return;

        Context ctx = currentContext();
        if (!shouldHandleNotification(sbn, rankingMap, s)) {
            synchronized (QUEUE_LOCK) {
                if (ACTIVE_QUEUE.remove(key) != null) {
                    pruneExpiredLocked(System.currentTimeMillis());
                    syncGroupIslandLocked(s, false);
                }
            }
            return;
        }

        SysuiReflect ref = sysuiRef;
        if (ref == null || ctx == null) return;

        try {
            NoticeContent content = extractContent(ctx, sbn);
            if (content.title.isEmpty() && content.bodyFull.isEmpty()) return;

            String pkg = sbn.getPackageName();
            int userId = resolveUserId(sbn);
            if (isAppVisibleInForeground(ctx, pkg, userId)) {
                synchronized (QUEUE_LOCK) {
                    if (ACTIVE_QUEUE.remove(key) != null) {
                        pruneExpiredLocked(System.currentTimeMillis());
                        syncGroupIslandLocked(s, false);
                    }
                }
                return;
            }
            Icon icon = extractSafeIcon(ctx, sbn, userId);
            PendingIntent clickPi = resolveClickIntent(ctx, sbn, key);
            long now = System.currentTimeMillis();
            long expireAt = s.autoHide ? (now + s.durationSec * 1000L) : Long.MAX_VALUE;
            ActiveNotice item = new ActiveNotice(key, pkg, userId, content, icon, clickPi, expireAt);

            synchronized (QUEUE_LOCK) {
                pruneExpiredLocked(now);
                ACTIVE_QUEUE.remove(key); // 移至尾部作为最新一条
                ACTIVE_QUEUE.put(key, item);
                while (ACTIVE_QUEUE.size() > MAX_ACTIVE_QUEUE) {
                    Iterator<String> it = ACTIVE_QUEUE.keySet().iterator();
                    if (!it.hasNext()) break;
                    it.next();
                    it.remove();
                }
                syncGroupIslandLocked(s, true);
            }
        } catch (Throwable t) {
            Log.w(TAG, "[IslandNotice] post failed pkg=" + sbn.getPackageName(), t);
        }
    }

    private static void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) return;
        String key = sbn.getKey();
        if (key == null || key.isEmpty()) return;
        synchronized (QUEUE_LOCK) {
            if (ACTIVE_QUEUE.remove(key) != null) {
                pruneExpiredLocked(System.currentTimeMillis());
                int remain = ACTIVE_QUEUE.size();
                syncGroupIslandLocked(IslandNoticeConfig.current(), false);
                Log.i(TAG, "[IslandNotice] removed key=" + key + " pkg=" + sbn.getPackageName()
                        + " remain=" + remain);
            }
        }
    }

    private static void onExpiryTick() {
        synchronized (QUEUE_LOCK) {
            long now = System.currentTimeMillis();
            boolean changed = pruneExpiredLocked(now);
            Snapshot s = IslandNoticeConfig.current();
            if (changed) {
                int remain = ACTIVE_QUEUE.size();
                syncGroupIslandLocked(s, false);
                Log.i(TAG, "[IslandNotice] expired tick remain=" + remain);
            } else {
                rescheduleExpiryLocked(now, s);
            }
        }
    }

    private static boolean pruneExpiredLocked(long now) {
        if (ACTIVE_QUEUE.isEmpty()) return false;
        boolean changed = false;
        Iterator<Map.Entry<String, ActiveNotice>> it = ACTIVE_QUEUE.entrySet().iterator();
        while (it.hasNext()) {
            ActiveNotice n = it.next().getValue();
            if (n.expireAtMs <= now) {
                it.remove();
                changed = true;
            }
        }
        return changed;
    }

    private static void rescheduleExpiryLocked(long now, Snapshot s) {
        Handler h = getMainHandler();
        if (h == null) return;
        h.removeCallbacks(EXPIRE_RUNNABLE);
        if (!s.on || !s.autoHide || ACTIVE_QUEUE.isEmpty()) return;
        long earliest = Long.MAX_VALUE;
        for (ActiveNotice n : ACTIVE_QUEUE.values()) {
            if (n.expireAtMs < earliest) {
                earliest = n.expireAtMs;
            }
        }
        if (earliest < Long.MAX_VALUE) {
            long delay = Math.max(50L, earliest - now);
            h.postDelayed(EXPIRE_RUNNABLE, delay);
        }
    }

    private static void syncGroupIslandLocked(Snapshot s, boolean isNewArrival) {
        SysuiReflect ref = sysuiRef;
        Handler h = getMainHandler();
        if (h != null) h.removeCallbacks(EXPIRE_RUNNABLE);

        if (!s.on || ACTIVE_QUEUE.isEmpty()) {
            if (groupPosted) {
                sendDelete(IslandNoticeConfig.GROUP_ISLAND_ID);
                groupPosted = false;
            }
            return;
        }
        if (ref == null) return;

        // 按最新优先收集活跃队列（LinkedHashMap 尾部为最新）
        List<ActiveNotice> newestFirst = new ArrayList<>(ACTIVE_QUEUE.size());
        for (ActiveNotice n : ACTIVE_QUEUE.values()) {
            newestFirst.add(n);
        }
        Collections.reverse(newestFirst);

        // 若队列中有非前台可见应用的通知，避免让正在前台可见的 (pkg, userId) 占据头位覆盖后台分身/其他应用胶囊
        if (newestFirst.size() >= 2) {
            List<IslandNoticeConfig.VisibleTask> fgTasks =
                    IslandNoticeConfig.queryVisibleForegroundTasks(currentContext());
            if (fgTasks != null && !fgTasks.isEmpty()) {
                List<ActiveNotice> bgOnly = new ArrayList<>(newestFirst.size());
                for (ActiveNotice n : newestFirst) {
                    if (!isNoticeVisibleInTasks(n, fgTasks)) {
                        bgOnly.add(n);
                    }
                }
                if (!bgOnly.isEmpty()) {
                    newestFirst = bgOnly;
                }
            }
        }

        int count = newestFirst.size();
        ActiveNotice latest = newestFirst.get(0);
        ActiveNotice secondIconNotice = null;
        int secondIconIdx = -1;
        if (count >= 2) {
            // 优先挑选不同应用或不同分身用户 (pkg, userId) 的最新通知图标，其次回退第 2 条通知图标
            for (int i = 1; i < count; i++) {
                ActiveNotice cand = newestFirst.get(i);
                if (!(TextUtils.equals(cand.pkg, latest.pkg) && cand.userId == latest.userId)
                        && cand.icon != null) {
                    secondIconNotice = cand;
                    secondIconIdx = i;
                    break;
                }
            }
            if (secondIconNotice == null) {
                secondIconNotice = newestFirst.get(1);
                secondIconIdx = 1;
            }
        }
        PendingIntent secondClickPi = count >= 2 ? newestFirst.get(1).clickPi : null;

        try {
            long now = System.currentTimeMillis();
            int priority = s.priorityLevel();
            Object bean = ref.mBeanCreateDefault.invoke(null);
            ref.mBeanSetOperation.invoke(bean, OP_POST);
            ref.mBeanSetId.invoke(bean, IslandNoticeConfig.GROUP_ISLAND_ID);
            ref.mBeanSetBusinessKey.invoke(bean, BUSINESS_NEW_SUPER_X);
            ref.mBeanSetAtomIslandsType.invoke(bean, ATOM_ISLAND_COMBINATION);
            ref.mBeanSetPriority.invoke(bean, priority);
            ref.mBeanSetScrollRemove.invoke(bean, Boolean.TRUE);
            ref.mBeanSetSourcePkg.invoke(bean, latest.pkg);
            if (ref.mBeanSetLandingInfo != null) {
                JSONObject landing = new JSONObject();
                landing.put("pkgName", latest.pkg);
                landing.put("type", "app");
                landing.put("isDeepLink", false);
                ref.mBeanSetLandingInfo.invoke(bean, landing.toString());
            }
            if (ref.mBeanSetTimestamp != null) {
                ref.mBeanSetTimestamp.invoke(bean, now);
            }
            ref.mBeanSetUserId.invoke(bean, latest.userId);
            ref.mBeanSetSupportKeyguardShow.invoke(bean, s.lockscreen);
            if (ref.mBeanSetDependExposure != null) {
                ref.mBeanSetDependExposure.invoke(bean, Boolean.FALSE);
            }
            if (ref.mBeanSetSupportNewNode != null && ref.mBeanSetNewNode != null) {
                if (isNewArrival || !groupPosted) {
                    currentNodeSeq = NODE_SEQ.incrementAndGet();
                }
                ref.mBeanSetSupportNewNode.invoke(bean, Boolean.TRUE);
                ref.mBeanSetNewNode.invoke(bean, currentNodeSeq);
            }

            // 自动收回（每条独立过期，此处给服务端留 2s 兜底缓冲，精确过期由 EXPIRE_RUNNABLE 调度）vs 常驻
            if (s.autoHide) {
                long maxExpire = now + 1000L;
                for (ActiveNotice n : newestFirst) {
                    if (n.expireAtMs < Long.MAX_VALUE && n.expireAtMs > maxExpire) {
                        maxExpire = n.expireAtMs;
                    }
                }
                long remainMs = Math.max(1000L, maxExpire - now);
                int showSec = (int) Math.max(2L, Math.min(Integer.MAX_VALUE / 2, (remainMs + 2999L) / 1000L));
                ref.mBeanSetShowTime.invoke(bean, showSec);
                ref.mBeanSetTimeout.invoke(bean, now + remainMs + 2000L);
            } else {
                ref.mBeanSetShowTime.invoke(bean, Integer.MAX_VALUE);
                ref.mBeanSetTimeout.invoke(bean, now + ((long) Integer.MAX_VALUE) * 1000L);
            }

            ref.mBeanSetClickResp.invoke(bean, latest.clickPi);
            if (s.bigCard) {
                ref.mBeanSetIslandClick.invoke(bean, 0);
            } else {
                ref.mBeanSetIslandClick.invoke(bean, latest.clickPi != null ? 1 : 2);
            }

            // 按 1 / 2 / 3+ 条通知分配左右翼模板与双图标载体
            int leftTpl;
            String leftText;
            String rightText;
            if (count == 1) {
                leftText = latest.content.capsuleLeft;
                rightText = latest.content.capsuleRight;
                leftTpl = !leftText.isEmpty()
                        ? IslandNoticeConfig.LEFT_TEMPLATE_ICON_TEXT
                        : IslandNoticeConfig.LEFT_TEMPLATE_ICON;
            } else if (count == 2) {
                String[] wings2 = allocateDualCapsuleWings(latest.content, latest.pkg);
                leftText = wings2[0];
                rightText = wings2[1];
                leftTpl = !leftText.isEmpty()
                        ? IslandNoticeConfig.LEFT_TEMPLATE_ICON_TEXT
                        : IslandNoticeConfig.LEFT_TEMPLATE_ICON;
            } else {
                // 3+ 条通知：左翼专注展示「双图标 + (+N) 数量标记」，右翼展示最新通知摘要，避免左翼 1 字截断
                leftTpl = IslandNoticeConfig.LEFT_TEMPLATE_ICON;
                leftText = "";
                rightText = formatMultiRightSummary(latest.content);
            }

            Object left = ref.mLeftCreate.invoke(null);
            ref.mLeftSetTemplate.invoke(left, leftTpl);
            if (leftTpl == IslandNoticeConfig.LEFT_TEMPLATE_ICON_TEXT) {
                ref.mLeftSetContent.invoke(left, leftText);
            }
            ref.mLeftSetIcon.invoke(left, latest.icon);
            ref.mBeanSetLeftIsland.invoke(bean, left);

            Object right = ref.mRightCreate.invoke(null);
            ref.mRightSetTemplate.invoke(right, IslandNoticeConfig.RIGHT_TEMPLATE_TEXT);
            ref.mRightSetContent.invoke(right, rightText);
            if (ref.mRightSetIcon != null) {
                ref.mRightSetIcon.invoke(right, secondIconNotice != null ? secondIconNotice.icon : null);
            }
            if (ref.mRightSetButtonClickResp != null) {
                ref.mRightSetButtonClickResp.invoke(right, secondClickPi);
            }
            ref.mBeanSetRightIsland.invoke(bean, right);

            // 跨进程 JSON v2 载体：传递合并数量、双图标归属及最多 4 条通知列表供 :island 左翼与大卡使用
            if (ref.mBeanSetBusinessFeature != null) {
                List<CardItem> items = Collections.emptyList();
                if (count >= 2) {
                    int limit = Math.min(count, IslandNoticeConfig.MAX_BIG_CARD_ITEMS);
                    items = new ArrayList<>(limit);
                    for (int i = 0; i < limit; i++) {
                        ActiveNotice an = newestFirst.get(i);
                        items.add(new CardItem(
                                an.pkg,
                                an.userId,
                                an.content.appName,
                                an.content.title,
                                an.content.bodyFull,
                                an.content.whenMs));
                    }
                }
                GroupPayload payload = new GroupPayload(
                        count,
                        latest.content.appName,
                        latest.content.title,
                        latest.content.bodyFull,
                        latest.content.whenMs,
                        latest.pkg,
                        count >= 2 ? latest.pkg : "",
                        count >= 2 && secondIconNotice != null ? secondIconNotice.pkg : "",
                        count >= 2 ? secondIconIdx : -1,
                        items);
                String encoded = IslandNoticeConfig.encodeGroupPayload(payload);
                if (!encoded.isEmpty()) {
                    ref.mBeanSetBusinessFeature.invoke(bean, encoded);
                }
            }

            ref.mPostIslandDataBean.invoke(ref.proxyInstance, bean);
            groupPosted = true;
            rescheduleExpiryLocked(now, s);
            Log.i(TAG, "[IslandNotice] posted id=" + IslandNoticeConfig.GROUP_ISLAND_ID + " count=" + count
                    + " pkg=" + latest.pkg + " u=" + latest.userId
                    + " prio=" + s.priorityMode + "(" + priority + ")"
                    + " leftTpl=" + leftTpl
                    + " autoHide=" + s.autoHide + " dur=" + s.durationSec
                    + " bigCard=" + s.bigCard + " lock=" + s.lockscreen);
        } catch (Throwable t) {
            Log.w(TAG, "[IslandNotice] syncGroupIsland failed count=" + count, t);
        }
    }

    private static void clearAllPostedIslandsAsync() {
        if (sysuiRef == null) return;
        Runnable task = () -> {
            int cleared;
            synchronized (QUEUE_LOCK) {
                cleared = ACTIVE_QUEUE.size();
                ACTIVE_QUEUE.clear();
                Handler h = getMainHandler();
                if (h != null) h.removeCallbacks(EXPIRE_RUNNABLE);
                if (groupPosted || cleared > 0) {
                    sendDelete(IslandNoticeConfig.GROUP_ISLAND_ID);
                    groupPosted = false;
                }
            }
            if (cleared > 0) {
                Log.i(TAG, "[IslandNotice] cleared posted islands count=" + cleared);
            }
        };
        runOnMain(task);
    }

    private static void refreshActiveQueueOnConfigChangeAsync(Snapshot s, boolean bumpNodeSeq) {
        if (sysuiRef == null) return;
        runOnMain(() -> {
            synchronized (QUEUE_LOCK) {
                long now = System.currentTimeMillis();
                pruneExpiredLocked(now);
                if (ACTIVE_QUEUE.isEmpty()) return;
                List<ActiveNotice> updated = new ArrayList<>(ACTIVE_QUEUE.size());
                for (ActiveNotice n : ACTIVE_QUEUE.values()) {
                    long newExp = s.autoHide ? (now + s.durationSec * 1000L) : Long.MAX_VALUE;
                    updated.add(n.withExpireAt(newExp));
                }
                ACTIVE_QUEUE.clear();
                for (ActiveNotice n : updated) {
                    ACTIVE_QUEUE.put(n.key, n);
                }
                syncGroupIslandLocked(s, bumpNodeSeq);
            }
        });
    }

    /** 检查精确 (pkg, userId) 实例是否正在前台可见；查询异常安全回退 false。 */
    static boolean isAppVisibleInForeground(Context ctx, String pkg, int userId) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            List<IslandNoticeConfig.VisibleTask> tasks = IslandNoticeConfig.queryVisibleForegroundTasks(ctx);
            if (tasks == null || tasks.isEmpty()) return false;
            for (IslandNoticeConfig.VisibleTask t : tasks) {
                if (t.matches(pkg, userId)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isNoticeVisibleInTasks(ActiveNotice n, List<IslandNoticeConfig.VisibleTask> tasks) {
        if (n == null || tasks == null) return false;
        for (IslandNoticeConfig.VisibleTask t : tasks) {
            if (t.matches(n.pkg, n.userId)) return true;
        }
        return false;
    }

    private static Handler getMainHandler() {
        Handler h = mainHandler;
        if (h != null) return h;
        Looper ml = Looper.getMainLooper();
        if (ml == null) return null;
        h = new Handler(ml);
        mainHandler = h;
        return h;
    }

    private static void runOnMain(Runnable task) {
        Handler h = getMainHandler();
        if (h != null && Looper.myLooper() != Looper.getMainLooper()) {
            h.post(task);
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
            title = IslandNoticeConfig.cleanSingleLine(firstNonEmpty(
                    extras.getCharSequence(Notification.EXTRA_TITLE),
                    extras.getCharSequence(Notification.EXTRA_TITLE_BIG),
                    extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)));

            // 正文提取优先级：EXTRA_BIG_TEXT -> MessagingStyle 最新消息 -> EXTRA_TEXT_LINES -> EXTRA_TEXT -> EXTRA_SUB_TEXT
            CharSequence bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
            if (!TextUtils.isEmpty(bigText)) {
                bodyFull = IslandNoticeConfig.cleanMultiLine(bigText);
                bodySummary = IslandNoticeConfig.cleanSingleLine(bigText);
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
                        String c = IslandNoticeConfig.cleanSingleLine(line);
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
                    bodyFull = IslandNoticeConfig.cleanMultiLine(text);
                    bodySummary = IslandNoticeConfig.cleanSingleLine(text);
                }
            }

            if (bodyFull.isEmpty()) {
                CharSequence sub = extras.getCharSequence(Notification.EXTRA_SUB_TEXT);
                if (!TextUtils.isEmpty(sub)) {
                    bodyFull = IslandNoticeConfig.cleanMultiLine(sub);
                    bodySummary = IslandNoticeConfig.cleanSingleLine(sub);
                }
            }
        }

        String[] wings = allocateCapsuleWings(appName, pkg, title, bodySummary);
        long whenMs = n.when > 0 ? n.when : sbn.getPostTime();
        if (whenMs <= 0) whenMs = System.currentTimeMillis();
        return new NoticeContent(appName, title, bodyFull, bodySummary, wings[0], wings[1], whenMs);
    }

    /** 2 条合并胶囊左右翼文案分配：左翼双图标占 ~36dp，旁侧紧凑放最新标题/应用名（<=8 视觉宽），右翼放正文摘要。 */
    private static String[] allocateDualCapsuleWings(NoticeContent content, String pkg) {
        String cleanBody = stripLeadingTitle(content.bodySummary, content.title);
        if (!content.title.isEmpty() && !cleanBody.isEmpty()) {
            return new String[]{
                    truncateVisual(content.title, LEFT_DUAL_VISUAL_MAX),
                    truncateVisual(cleanBody, RIGHT_VISUAL_MAX)
            };
        }
        String primary = !content.title.isEmpty() ? content.title : content.bodySummary;
        if (primary.isEmpty()) {
            return new String[]{"", ""};
        }
        boolean usableApp = !content.appName.isEmpty()
                && !content.appName.equals(primary)
                && !content.appName.equals(pkg);
        if (usableApp) {
            return new String[]{
                    truncateVisual(content.appName, LEFT_DUAL_VISUAL_MAX),
                    truncateVisual(primary, RIGHT_VISUAL_MAX)
            };
        }
        return new String[]{"", truncateVisual(primary, RIGHT_VISUAL_MAX)};
    }

    /** 3+ 条合并胶囊右翼摘要：左翼专注展示「双图标 + (+N) 数量标记」，右翼紧凑合并最新标题与正文。 */
    private static String formatMultiRightSummary(NoticeContent content) {
        String cleanBody = stripLeadingTitle(content.bodySummary, content.title);
        if (!content.title.isEmpty() && !cleanBody.isEmpty()) {
            return truncateVisual(content.title + ": " + cleanBody, RIGHT_VISUAL_MAX);
        }
        String primary = !content.title.isEmpty() ? content.title : content.bodySummary;
        if (primary.isEmpty()) primary = content.appName;
        return truncateVisual(primary, RIGHT_VISUAL_MAX);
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
            String text = IslandNoticeConfig.cleanSingleLine(mb.getCharSequence("text"));
            if (text.isEmpty()) continue;
            String sender = "";
            Person person = getSenderPerson(mb);
            if (person != null && person.getName() != null) {
                sender = IslandNoticeConfig.cleanSingleLine(person.getName());
            }
            if (sender.isEmpty()) {
                sender = IslandNoticeConfig.cleanSingleLine(mb.getCharSequence("sender"));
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
                    mGetActivityAsUser = IslandNoticeConfig.findMethod(PendingIntent.class, "getActivityAsUser",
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

    private static Icon extractSafeIcon(Context ctx, StatusBarNotification sbn, int userId) {
        Notification n = sbn.getNotification();
        String pkg = sbn.getPackageName();

        // 1. 优先 largeIcon（如聊天头像），统一缩放至 <= 96px 位图，杜绝 Binder 过大异常
        Icon large = n.getLargeIcon();
        if (large != null) {
            Icon bounded = toBoundedBitmapIcon(ctx, large);
            if (bounded != null) return bounded;
        }

        // 2. 应用全彩图标（深色液态玻璃与原生黑底均清晰辨识；分身用户叠加系统分身角标）
        if (pkg != null && !pkg.isEmpty()) {
            String cacheKey = pkg + ":" + userId;
            Icon cached = APP_ICON_CACHE.get(cacheKey);
            if (cached != null) return cached;
            try {
                PackageManager pm = ctx.getPackageManager();
                Drawable d = pm.getApplicationIcon(pkg);
                if (d != null && userId > 0) {
                    try {
                        UserHandle uh = IslandNoticeConfig.userHandleOf(userId);
                        if (uh != null) {
                            Drawable badged = pm.getUserBadgedIcon(d, uh);
                            if (badged != null) d = badged;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                Bitmap bmp = drawableToBitmap(d, IslandNoticeConfig.ICON_MAX_PX);
                if (bmp != null) {
                    Icon icon = Icon.createWithBitmap(bmp);
                    if (APP_ICON_CACHE.size() > 128) APP_ICON_CACHE.clear();
                    APP_ICON_CACHE.put(cacheKey, icon);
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
            Bitmap bmp = drawableToBitmap(d, IslandNoticeConfig.ICON_MAX_PX);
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
    // 3. 系统上下文与日志工具
    // =========================================================================

    private static int resolveUserId(StatusBarNotification sbn) {
        UserHandle user = sbn.getUser();
        if (user == null) return 0;
        try {
            if (!userGetIdentifierResolved) {
                userGetIdentifierResolved = true;
                mUserGetIdentifier = IslandNoticeConfig.findMethod(UserHandle.class, "getIdentifier");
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
