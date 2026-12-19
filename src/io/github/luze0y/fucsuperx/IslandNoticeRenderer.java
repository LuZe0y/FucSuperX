package io.github.luze0y.fucsuperx;

import android.app.Application;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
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

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;
import io.github.luze0y.fucsuperx.IslandNoticeConfig.CardItem;
import io.github.luze0y.fucsuperx.IslandNoticeConfig.GroupPayload;

/**
 * 普通通知上原子岛：com.vivo.systemuiplugin:island 进程渲染层。
 *
 * 职责：
 * 1. Hook IslandUtils.isClickable / AtomSideIslandTemplate：允许 fsx_noti_ 主/副胶囊点击展开大卡；
 * 2. Hook AtomMainIslandLeftTemplate：2+ 条通知合并态渲染「双图标叠层 + (+N) 圆角药丸徽标」，
 *    并处理进出合并态同步切换、大卡收起恢复及双岛紧凑布局；
 * 3. Hook NewSuperXLoader.generateCardView：渲染单条/多条合并原生通知详情大卡（透明底托无缝适配
 *    新版纯黑底液态玻璃与原版黑底，高对比纯白文字层级，点击经 BigCardLoadUtils 跳转）。
 *
 * 严禁引用任何 StatusBarNotification / ACTIVE_QUEUE / IslandServiceProxy 等 SystemUI 侧类。
 */
final class IslandNoticeRenderer {
    private static final String TAG = IslandNoticeConfig.TAG;

    // :island 进程精确类名（已核验 SystemUIPlugin 17.0.8.42）
    private static final String CLS_ISLAND_UTILS = "com.vivo.island.utils.IslandUtils";
    private static final String CLS_BIG_CARD_UTILS = "com.vivo.island.utils.BigCardLoadUtils";
    private static final String CLS_NEW_SUPERX_LOADER = "com.vivo.island.data.NewSuperXLoader";
    private static final String CLS_ATOM_BEAN = "com.vivo.island.data.AtomIslandsBean";
    private static final String CLS_DATA_CTRL = "com.vivo.island.data.AtomIslandsDataController";
    private static final String CLS_LEFT_TEMPLATE = "com.vivo.island.template.AtomMainIslandLeftTemplate";
    private static final String CLS_SIDE_TEMPLATE = "com.vivo.island.template.AtomSideIslandTemplate";
    private static final String CLS_CAPSULE_CONTENT_VIEW = "com.vivo.island.view.CapsuleContentView";
    private static final String CLS_UPDATE_MONITOR = "com.vivo.island.widget.VivoIslandUpdateMonitor";
    private static final String CLS_AMBIENT_STATE = "com.vivo.island.state.IslandAmbientState";

    private static final class IslandReflect {
        final Method mBeanGetId;
        final Method mBeanGetIslandClick;
        final Method mBeanGetClickResp;
        final Method mBeanGetRightButtonPi;
        final Method mBeanGetLeftIcon;
        final Method mBeanGetRightIcon;
        final Method mBeanGetLeftTemplate;
        final Method mBeanGetBusinessFeature;
        final Method mBeanGetRightContent;
        final Method mBeanGetSourcePkg;
        final Method mBeanGetTimestamp;
        final Method mBeanGetUserId;
        final Method mBeanGetLandingPkg;

        final Method mCapsuleSetContentView;
        final Method mBigCardGetInstance;
        final Method mBigCardStartPendingIntent;
        final Method mIslandUtilsStartPendingIntent;
        final Method mDataCtrlGetInstance;
        final Method mDataCtrlHandleClick;
        final Method mDataCtrlHandleReasonToDefault;
        final Method mDataCtrlResetDelayUpdate;
        final Method mDataCtrlHandleReceivers;
        final Method mDataCtrlUpdateView;
        final Field fDataCtrlReceivers;
        final int reasonPageChange;

        final Field fLeftImageSwitcher;
        final Field fLeftTextSwitcher;
        final Field fLeftGenEffectView;
        final Field fLeftMainBean;
        final Field fLeftLastIcon;
        final Field fLeftAmbientState;
        final Field fAmbientBaseState;
        final Field fLeftDefaultIconSize;
        final Field fLeftDefaultIconRoundSize;
        final Field fLeftIconPadding;
        final Field fLeftIconTextSpacing;

        IslandReflect(ClassLoader cl) throws Throwable {
            Class<?> cBean = Class.forName(CLS_ATOM_BEAN, false, cl);
            Class<?> cCap = Class.forName(CLS_CAPSULE_CONTENT_VIEW, false, cl);
            Class<?> cBig = Class.forName(CLS_BIG_CARD_UTILS, false, cl);
            Class<?> cUtils = Class.forName(CLS_ISLAND_UTILS, false, cl);
            Class<?> cCtrl = Class.forName(CLS_DATA_CTRL, false, cl);

            mBeanGetId = IslandNoticeConfig.requireMethod(cBean, "getId");
            mBeanGetIslandClick = IslandNoticeConfig.requireMethod(cBean, "getIslandClick");
            mBeanGetClickResp = IslandNoticeConfig.requireMethod(cBean, "getClickIslandResp");
            mBeanGetRightButtonPi = IslandNoticeConfig.findMethod(cBean, "getRightButtonPendingIntent");
            mBeanGetLeftIcon = IslandNoticeConfig.requireMethod(cBean, "getLeftIcon");
            mBeanGetRightIcon = IslandNoticeConfig.requireMethod(cBean, "getRightIcon");
            mBeanGetLeftTemplate = IslandNoticeConfig.findMethod(cBean, "getLeftTemplate");
            mBeanGetBusinessFeature = IslandNoticeConfig.findMethod(cBean, "getBusinessFeature");
            mBeanGetRightContent = IslandNoticeConfig.findMethod(cBean, "getRightContent");
            mBeanGetSourcePkg = IslandNoticeConfig.findMethod(cBean, "getSourcePackageName");
            mBeanGetTimestamp = IslandNoticeConfig.findMethod(cBean, "getTimestamp");
            mBeanGetUserId = IslandNoticeConfig.findMethod(cBean, "getUserId");
            mBeanGetLandingPkg = IslandNoticeConfig.findMethod(cBean, "getLandingInfoPackageName");

            mCapsuleSetContentView = IslandNoticeConfig.requireMethod(cCap, "setContentView", View.class);
            mBigCardGetInstance = IslandNoticeConfig.findMethod(cBig, "getInstance");
            mBigCardStartPendingIntent = IslandNoticeConfig.findMethod(cBig, "startCardClickPendingIntent", PendingIntent.class);
            mIslandUtilsStartPendingIntent = IslandNoticeConfig.findMethod(cUtils, "startPendingIntent", Context.class, PendingIntent.class);
            mDataCtrlGetInstance = IslandNoticeConfig.findMethod(cCtrl, "getInstance");
            mDataCtrlHandleClick = IslandNoticeConfig.findMethod(cCtrl, "handleIslandClickEvent", int.class);
            mDataCtrlHandleReasonToDefault = IslandNoticeConfig.findMethod(cCtrl, "handleReasonToDefault", int.class);
            mDataCtrlResetDelayUpdate = IslandNoticeConfig.findMethod(cCtrl, "resetNeedDelayUpdate", int.class);
            mDataCtrlHandleReceivers = IslandNoticeConfig.findMethod(cCtrl, "handleAtomIslandReceiversData", HashMap.class);
            mDataCtrlUpdateView = IslandNoticeConfig.findMethod(cCtrl, "updateIslandView", int.class);
            fDataCtrlReceivers = IslandNoticeConfig.findField(cCtrl, "mAtomIslandReceivers");

            int pageReason = 1;
            try {
                Class<?> cState = Class.forName(CLS_AMBIENT_STATE, false, cl);
                Field fReason = IslandNoticeConfig.findField(cState, "REASON_PAGE_CHANGE");
                if (fReason != null) {
                    pageReason = fReason.getInt(null);
                }
            } catch (Throwable ignored) {
            }
            reasonPageChange = pageReason;

            Field fImg = null, fTxt = null, fGen = null, fMain = null, fLastIcon = null;
            Field fAmb = null, fAmbState = null, fDefSz = null, fDefRd = null, fIconPad = null, fGap = null;
            try {
                Class<?> cLeftTpl = Class.forName(CLS_LEFT_TEMPLATE, false, cl);
                fImg = IslandNoticeConfig.findField(cLeftTpl, "mImageSwitcher");
                fTxt = IslandNoticeConfig.findField(cLeftTpl, "mTextSwitcher");
                fGen = IslandNoticeConfig.findField(cLeftTpl, "mGeneratingEffectView");
                fMain = IslandNoticeConfig.findField(cLeftTpl, "mAtomIslandMainBean");
                fLastIcon = IslandNoticeConfig.findField(cLeftTpl, "mLastLeftIcon");
                fAmb = IslandNoticeConfig.findField(cLeftTpl, "mIslandAmbientState");
                fDefSz = IslandNoticeConfig.findField(cLeftTpl, "mDefaultIconSize");
                fDefRd = IslandNoticeConfig.findField(cLeftTpl, "mDefaultIconRoundSize");
                fIconPad = IslandNoticeConfig.findField(cLeftTpl, "mIconPadding");
                fGap = IslandNoticeConfig.findField(cLeftTpl, "mIconTextSpacing");
                if (fAmb != null) {
                    fAmbState = IslandNoticeConfig.findField(fAmb.getType(), "islandBaseState");
                }
            } catch (Throwable ignored) {
            }
            fLeftImageSwitcher = fImg;
            fLeftTextSwitcher = fTxt;
            fLeftGenEffectView = fGen;
            fLeftMainBean = fMain;
            fLeftLastIcon = fLastIcon;
            fLeftAmbientState = fAmb;
            fAmbientBaseState = fAmbState;
            fLeftDefaultIconSize = fDefSz;
            fLeftDefaultIconRoundSize = fDefRd;
            fLeftIconPadding = fIconPad;
            fLeftIconTextSpacing = fGap;
        }
    }

    private static final Set<ClassLoader> HOOKED_ISLAND = Collections.newSetFromMap(new WeakHashMap<>());
    private static volatile IslandReflect islandRef;

    /** :island 进程左翼模板弱引用映射（零内存泄漏，离开合并态立即隐藏并释放位图）。 */
    private static final Map<View, MultiNoticeLeftView> LEFT_MULTI_VIEWS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final ConcurrentHashMap<String, String> APP_LABEL_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Icon> APP_ICON_CACHE = new ConcurrentHashMap<>();

    private static volatile Context cachedAppContext;
    private static volatile Handler mainHandler;
    private static volatile Method mGetActivityAsUser;
    private static volatile boolean getActivityAsUserResolved;

    private static final Object FG_LOCK = new Object();
    private static String lastFgPkg = "";
    private static int lastFgUserId = -1;
    private static long lastFgUpdatedMs;
    private static final Runnable USER_SWITCH_REFRESH_RUNNABLE = IslandNoticeRenderer::refreshControllerForUserSwitch;

    /** 标记通知大卡主图标（供 IslandGlass 莫奈取色优先识别）。 */
    static final Object MONET_PRIMARY_TAG = new Object();

    private IslandNoticeRenderer() {
    }

    /** 只读辅助接口：判断是否为通知详情大卡中的主图标 ImageView。 */
    static boolean isPrimaryNoticeIcon(View v) {
        return v instanceof ImageView && v.getTag() == MONET_PRIMARY_TAG;
    }

    /** 只读辅助接口：若 v 为合并态双图标左翼视图，返回其缓存位图并填入前层最新图标的源矩形（零分配）。 */
    static Bitmap peekDualIconBitmap(View v, Rect outSrcRect) {
        if (!(v instanceof DualIconView)) return null;
        DualIconView dv = (DualIconView) v;
        Bitmap b = dv.cachedBmp;
        if (b == null || b.isRecycled() || dv.outW <= 0 || dv.outH <= 0) return null;
        if (outSrcRect != null) {
            int size = dv.frontSizePx > 0 ? dv.frontSizePx : Math.min(b.getWidth(), b.getHeight());
            int left = Math.max(0, Math.min(dv.frontLeftPx, Math.max(0, b.getWidth() - size)));
            int right = Math.min(b.getWidth(), left + size);
            int bottom = Math.min(b.getHeight(), size);
            outSrcRect.set(left, 0, right, bottom);
        }
        return b;
    }

    /** 安装 com.vivo.systemuiplugin:island 进程大卡展开与多条合并左翼渲染 Hook（仅限 fsx_noti_ 前缀）。 */
    static void install(XposedModule module, ClassLoader cl) {
        if (module == null || cl == null) return;
        synchronized (HOOKED_ISLAND) {
            if (!HOOKED_ISLAND.add(cl)) return;
        }
        try {
            islandRef = new IslandReflect(cl);
        } catch (Throwable t) {
            synchronized (HOOKED_ISLAND) {
                HOOKED_ISLAND.remove(cl);
            }
            warn(module, "[IslandNotice] island reflect init failed", t);
            return;
        }

        // Hook 1: IslandUtils.isClickable(AtomIslandsBean) — 主胶囊点击允许展开大卡
        try {
            Class<?> cUtils = Class.forName(CLS_ISLAND_UTILS, false, cl);
            Class<?> cBean = Class.forName(CLS_ATOM_BEAN, false, cl);
            Method mClickable = IslandNoticeConfig.findMethod(cUtils, "isClickable", cBean);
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

        // Hook 2: AtomSideIslandTemplate 点击 — 副胶囊点击也允许展开大卡
        try {
            Class<?> cSide = Class.forName(CLS_SIDE_TEMPLATE, false, cl);
            final Field fSideBean = IslandNoticeConfig.findField(cSide, "mAtomIslandSideBean");
            Method mSideClick = IslandNoticeConfig.findMethod(cSide, "lambda$onFinishInflate$0", View.class);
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

        // Hook 3: NewSuperXLoader.generateCardView(CapsuleContentView, AtomIslandsBean) — 渲染详情大卡
        try {
            Class<?> cLoader = Class.forName(CLS_NEW_SUPERX_LOADER, false, cl);
            Class<?> cCap = Class.forName(CLS_CAPSULE_CONTENT_VIEW, false, cl);
            Class<?> cBean = Class.forName(CLS_ATOM_BEAN, false, cl);
            Method mGenCard = IslandNoticeConfig.findMethod(cLoader, "generateCardView", cCap, cBean);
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

        // Hook 4-10: AtomMainIslandLeftTemplate — 多条合并通知左翼清晰显示「双图标 + (+N) 数量标记」
        try {
            Class<?> cLeftTpl = Class.forName(CLS_LEFT_TEMPLATE, false, cl);
            Class<?> cBean = Class.forName(CLS_ATOM_BEAN, false, cl);

            Method mUpdateView = IslandNoticeConfig.findMethod(cLeftTpl, "updateView", cBean);
            if (mUpdateView != null) {
                module.hook(mUpdateView).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object self = chain.getThisObject();
                    Object bean = chain.getArg(0);
                    GroupPayload payload = null;
                    boolean nowMerged = false;
                    boolean wasMerged;
                    MultiNoticeLeftView mv = null;
                    try {
                        if (self instanceof LinearLayout) {
                            LinearLayout tpl = (LinearLayout) self;
                            mv = LEFT_MULTI_VIEWS.get(tpl);
                            wasMerged = mv != null && mv.getVisibility() == View.VISIBLE;
                            if (isOurAtomBean(bean)) {
                                payload = parseGroupPayload(bean);
                                nowMerged = payload != null && payload.count >= 2;
                            }
                            if (wasMerged != nowMerged) {
                                // 进出合并态时清空 mLastLeftIcon 并同步切换，确保原版完整刷新且不触发异步动画错位
                                if (wasMerged && mv != null) {
                                    mv.suppressAnim = true;
                                    mv.clearAndHide();
                                }
                                clearLeftLastIcon(tpl);
                            }
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "[IslandNotice] leftTemplate pre-updateView error", t);
                    }

                    Object ret;
                    try {
                        ret = chain.proceed();
                    } finally {
                        if (mv != null) mv.suppressAnim = false;
                    }

                    try {
                        if (self instanceof LinearLayout) {
                            LinearLayout tpl = (LinearLayout) self;
                            if (nowMerged) {
                                applyMergedLeftView(tpl, bean, payload);
                            } else {
                                MultiNoticeLeftView cur = LEFT_MULTI_VIEWS.get(tpl);
                                if (cur != null) {
                                    cur.clearAndHide();
                                }
                            }
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "[IslandNotice] leftTemplate post-updateView error", t);
                    }
                    return ret;
                });
                info(module, "[IslandNotice] hook installed [island]: " + CLS_LEFT_TEMPLATE + ".updateView");
            } else {
                warn(module, "[IslandNotice] method not found: AtomMainIslandLeftTemplate.updateView", null);
            }

            Method mSetVisBool = IslandNoticeConfig.findMethod(cLeftTpl, "setLeftIconViewVisible", boolean.class);
            if (mSetVisBool != null) {
                module.hook(mSetVisBool).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof LinearLayout) {
                            LinearLayout tpl = (LinearLayout) self;
                            Object mainBean = readLeftMainBean(tpl);
                            if (isOurMergedBean(mainBean)) {
                                // 原版 1 参重载用 mImageSwitcher.getVisibility()==0 推导可见性，合并态下 mImageSwitcher 为 GONE，
                                // 若放行会把左翼错误置为 GONE（导致大卡展开再收起后左翼变空白）
                                hideNativeLeftIcons(tpl);
                                return null;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                info(module, "[IslandNotice] hook installed [island]: " + CLS_LEFT_TEMPLATE + ".setLeftIconViewVisible(boolean)");
            }

            Method mSetVis = IslandNoticeConfig.findMethod(cLeftTpl, "setLeftIconViewVisible", boolean.class, int.class);
            if (mSetVis != null) {
                module.hook(mSetVis).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    try {
                        Object self = chain.getThisObject();
                        Object visObj = chain.getArg(1);
                        int vis = visObj instanceof Integer ? (Integer) visObj : View.GONE;
                        if (self instanceof LinearLayout) {
                            LinearLayout tpl = (LinearLayout) self;
                            Object mainBean = readLeftMainBean(tpl);
                            GroupPayload payload = isOurAtomBean(mainBean) ? parseGroupPayload(mainBean) : null;
                            if (payload != null && payload.count >= 2) {
                                MultiNoticeLeftView mv = LEFT_MULTI_VIEWS.get(tpl);
                                if (vis == View.VISIBLE) {
                                    if (mv == null || mv.isEmpty()) {
                                        applyMergedLeftView(tpl, mainBean, payload);
                                    } else {
                                        hideNativeLeftIcons(tpl);
                                        mv.setVisibility(View.VISIBLE);
                                    }
                                    return null;
                                } else if (mv != null) {
                                    mv.setVisibility(vis);
                                }
                            } else {
                                MultiNoticeLeftView mv = LEFT_MULTI_VIEWS.get(tpl);
                                if (mv != null && mv.getVisibility() != View.GONE) {
                                    mv.clearAndHide();
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                info(module, "[IslandNotice] hook installed [island]: " + CLS_LEFT_TEMPLATE + ".setLeftIconViewVisible");
            }

            Method mAttach = IslandNoticeConfig.findMethod(cLeftTpl, "onAttachedToWindow");
            if (mAttach != null) {
                module.hook(mAttach).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object ret = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof LinearLayout) {
                            restoreMergedLeftViewIfNeeded((LinearLayout) self);
                        }
                    } catch (Throwable ignored) {
                    }
                    return ret;
                });
                info(module, "[IslandNotice] hook installed [island]: " + CLS_LEFT_TEMPLATE + ".onAttachedToWindow");
            }

            Method mVisChanged = IslandNoticeConfig.findMethod(cLeftTpl, "onVisibilityChanged", View.class, int.class);
            if (mVisChanged != null) {
                module.hook(mVisChanged).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object ret = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        Object visObj = chain.getArg(1);
                        if (self instanceof LinearLayout
                                && visObj instanceof Integer
                                && ((Integer) visObj) == View.VISIBLE) {
                            restoreMergedLeftViewIfNeeded((LinearLayout) self);
                        }
                    } catch (Throwable ignored) {
                    }
                    return ret;
                });
                info(module, "[IslandNotice] hook installed [island]: " + CLS_LEFT_TEMPLATE + ".onVisibilityChanged");
            }

            Method mNeedAnim = IslandNoticeConfig.findMethod(cLeftTpl, "needAnimation", int.class);
            if (mNeedAnim != null) {
                module.hook(mNeedAnim).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof LinearLayout) {
                            LinearLayout tpl = (LinearLayout) self;
                            MultiNoticeLeftView mv = LEFT_MULTI_VIEWS.get(tpl);
                            boolean mvActive = mv != null && (mv.getVisibility() == View.VISIBLE || mv.suppressAnim);
                            if (mvActive || isOurMergedBean(readLeftMainBean(tpl))) {
                                // 合并通知切换同步更新，避免 IslandElementAnimator 异步恢复 mImageSwitcher
                                return Boolean.FALSE;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                info(module, "[IslandNotice] hook installed [island]: " + CLS_LEFT_TEMPLATE + ".needAnimation");
            }

            Method mDetach = IslandNoticeConfig.findMethod(cLeftTpl, "onDetachedFromWindow");
            if (mDetach != null) {
                module.hook(mDetach).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object ret = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof LinearLayout) {
                            MultiNoticeLeftView mv = LEFT_MULTI_VIEWS.get(self);
                            if (mv != null) {
                                mv.clearAndHide();
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return ret;
                });
                info(module, "[IslandNotice] hook installed [island]: " + CLS_LEFT_TEMPLATE + ".onDetachedFromWindow");
            }
        } catch (Throwable t) {
            warn(module, "[IslandNotice] hook AtomMainIslandLeftTemplate failed", t);
        }

        // Hook 11: AtomIslandsDataController.shouldHideIsland — 修复应用分身 (u999/u666 vs u0) 前台误判隐藏
        try {
            Class<?> cCtrl = Class.forName(CLS_DATA_CTRL, false, cl);
            Class<?> cBean = Class.forName(CLS_ATOM_BEAN, false, cl);
            Method mShouldHide = IslandNoticeConfig.findMethod(cCtrl, "shouldHideIsland",
                    cBean, CopyOnWriteArraySet.class);
            if (mShouldHide == null) {
                for (Method m : cCtrl.getDeclaredMethods()) {
                    if ("shouldHideIsland".equals(m.getName()) && m.getParameterCount() == 2) {
                        m.setAccessible(true);
                        mShouldHide = m;
                        break;
                    }
                }
            }
            if (mShouldHide != null) {
                module.hook(mShouldHide).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object ret = chain.proceed();
                    if (!Boolean.TRUE.equals(ret)) {
                        return ret;
                    }
                    try {
                        Object bean = chain.getArg(0);
                        if (shouldAllowDualUserIsland(bean)) {
                            return Boolean.FALSE;
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "[IslandNotice] shouldHideIsland dual-user check error", t);
                    }
                    return ret;
                });
                info(module, "[IslandNotice] hook installed [island]: " + CLS_DATA_CTRL + ".shouldHideIsland");
            } else {
                warn(module, "[IslandNotice] method not found: AtomIslandsDataController.shouldHideIsland", null);
            }
        } catch (Throwable t) {
            warn(module, "[IslandNotice] hook AtomIslandsDataController.shouldHideIsland failed", t);
        }

        // Hook 12: VivoIslandUpdateMonitor 前台切换事件 — 主应用 u0 <-> 分身 u999 直接切换时强制重算显隐
        installForegroundUserSwitchHooks(module, cl);
    }

    private static void installForegroundUserSwitchHooks(XposedModule module, ClassLoader cl) {
        int hookedFg = 0;
        int hookedResumed = 0;
        for (int i = 1; i <= 12; i++) {
            Class<?> inner;
            try {
                inner = Class.forName(CLS_UPDATE_MONITOR + "$" + i, false, cl);
            } catch (ClassNotFoundException ignored) {
                continue;
            } catch (Throwable ignored) {
                continue;
            }
            try {
                for (Method m : inner.getDeclaredMethods()) {
                    String name = m.getName();
                    Class<?>[] pts = m.getParameterTypes();
                    if ("onForegroundActivitiesChanged".equals(name)
                            && pts.length >= 4
                            && pts[0] == int.class
                            && pts[1] == int.class
                            && pts[2] == boolean.class
                            && pts[3] == String.class) {
                        m.setAccessible(true);
                        final int paramCount = pts.length;
                        module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                            Object ret = chain.proceed();
                            try {
                                if (Boolean.TRUE.equals(chain.getArg(2))) {
                                    Object uidObj = chain.getArg(1);
                                    if (uidObj instanceof Integer) {
                                        String pkg = null;
                                        if (paramCount >= 6) {
                                            Object cpnObj = chain.getArg(5);
                                            if (cpnObj instanceof ComponentName) {
                                                pkg = ((ComponentName) cpnObj).getPackageName();
                                            }
                                        }
                                        if (pkg == null || pkg.isEmpty()) {
                                            Object pkgObj = chain.getArg(3);
                                            if (pkgObj instanceof String) pkg = (String) pkgObj;
                                        }
                                        onForegroundUserObserved(pkg, (Integer) uidObj);
                                    }
                                }
                            } catch (Throwable t) {
                                Log.w(TAG, "[IslandNotice] onForegroundActivitiesChanged hook error", t);
                            }
                            return ret;
                        });
                        hookedFg++;
                        info(module, "[IslandNotice] hook installed [island]: "
                                + inner.getName() + ".onForegroundActivitiesChanged");
                    } else if ("activityResumed".equals(name)
                            && pts.length == 3
                            && pts[0] == int.class
                            && pts[1] == int.class
                            && pts[2] == ComponentName.class) {
                        m.setAccessible(true);
                        module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                            Object ret = chain.proceed();
                            try {
                                Object uidObj = chain.getArg(1);
                                Object cpnObj = chain.getArg(2);
                                if (uidObj instanceof Integer && cpnObj instanceof ComponentName) {
                                    onForegroundUserObserved(((ComponentName) cpnObj).getPackageName(), (Integer) uidObj);
                                }
                            } catch (Throwable t) {
                                Log.w(TAG, "[IslandNotice] activityResumed hook error", t);
                            }
                            return ret;
                        });
                        hookedResumed++;
                        info(module, "[IslandNotice] hook installed [island]: "
                                + inner.getName() + ".activityResumed");
                    }
                }
            } catch (Throwable t) {
                warn(module, "[IslandNotice] hook inner monitor failed: " + inner.getName(), t);
            }
        }
        if (hookedFg == 0 && hookedResumed == 0) {
            warn(module, "[IslandNotice] no VivoIslandUpdateMonitor foreground observer hook found", null);
        }
    }

    /**
     * 当原生 shouldHideIsland 判定隐藏时，按真实可见任务 (pkg, userId) 二次校验：
     * - 仅当存在可见任务满足 landingPkg + bean.getUserId() 精确匹配时才维持隐藏（返回 false）；
     * - 若前台可见该包但 userId 全不匹配（或最近 1.5s 内同包切到了另一 userId），强制放行上岛（返回 true）；
     * - 任务查询异常或为空时回退原生隐藏逻辑（返回 false），绝不破坏正常前台隐藏。
     */
    private static boolean shouldAllowDualUserIsland(Object bean) {
        IslandReflect ref = islandRef;
        if (ref == null || bean == null || ref.mBeanGetUserId == null || ref.mBeanGetLandingPkg == null) {
            return false;
        }
        try {
            Object uidObj = ref.mBeanGetUserId.invoke(bean);
            if (!(uidObj instanceof Integer)) return false;
            int beanUserId = (Integer) uidObj;
            if (beanUserId < 0) return false;

            Object pkgObj = ref.mBeanGetLandingPkg.invoke(bean);
            if (!(pkgObj instanceof String)) return false;
            String landingPkg = (String) pkgObj;
            if (landingPkg.isEmpty()) return false;

            List<IslandNoticeConfig.VisibleTask> tasks =
                    IslandNoticeConfig.queryVisibleForegroundTasks(currentContext());
            if (tasks == null || tasks.isEmpty()) {
                return false;
            }

            boolean samePkgDiffUser = false;
            for (IslandNoticeConfig.VisibleTask t : tasks) {
                if (t.matches(landingPkg, beanUserId)) {
                    return false;
                }
                if (t.matchesPackage(landingPkg)) {
                    samePkgDiffUser = true;
                }
            }
            if (samePkgDiffUser) {
                Log.i(TAG, "[IslandNotice] allow dual-user island pkg=" + landingPkg
                        + " beanUser=" + beanUserId + " visibleTasks=" + tasks.size());
                return true;
            }
            // 刚切入同包另一用户但 WM 尚未翻完 isVisible 时的极短过渡兜底
            synchronized (FG_LOCK) {
                if (landingPkg.equals(lastFgPkg)
                        && lastFgUserId >= 0
                        && lastFgUserId != beanUserId
                        && (SystemClock.uptimeMillis() - lastFgUpdatedMs) < 1500L) {
                    Log.i(TAG, "[IslandNotice] allow dual-user island (fg-transition) pkg=" + landingPkg
                            + " beanUser=" + beanUserId + " fgUser=" + lastFgUserId);
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "[IslandNotice] shouldAllowDualUserIsland failed", t);
            return false;
        }
    }

    private static void onForegroundUserObserved(String pkg, int uid) {
        if (pkg == null || pkg.isEmpty() || uid < 0) return;
        int userId = uid / 100000;
        boolean samePkgDiffUser;
        synchronized (FG_LOCK) {
            samePkgDiffUser = pkg.equals(lastFgPkg) && lastFgUserId >= 0 && lastFgUserId != userId;
            lastFgPkg = pkg;
            lastFgUserId = userId;
            lastFgUpdatedMs = SystemClock.uptimeMillis();
        }
        if (samePkgDiffUser) {
            Log.i(TAG, "[IslandNotice] fg user switched same pkg=" + pkg + " newUser=" + userId);
            scheduleUserSwitchRefresh();
        }
    }

    private static void scheduleUserSwitchRefresh() {
        Handler h = getMainHandler();
        if (h == null) return;
        h.removeCallbacks(USER_SWITCH_REFRESH_RUNNABLE);
        h.post(USER_SWITCH_REFRESH_RUNNABLE);
        h.postDelayed(USER_SWITCH_REFRESH_RUNNABLE, 150L);
    }

    private static void refreshControllerForUserSwitch() {
        IslandReflect ref = islandRef;
        if (ref == null || ref.mDataCtrlGetInstance == null) return;
        try {
            Object ctrl = ref.mDataCtrlGetInstance.invoke(null);
            if (ctrl == null) return;
            Object receivers = ref.fDataCtrlReceivers != null ? ref.fDataCtrlReceivers.get(ctrl) : null;
            if (receivers instanceof Map && ((Map<?, ?>) receivers).isEmpty()) {
                return;
            }
            if (ref.mDataCtrlResetDelayUpdate != null) {
                try {
                    ref.mDataCtrlResetDelayUpdate.invoke(ctrl, 1);
                    ref.mDataCtrlResetDelayUpdate.invoke(ctrl, 2);
                } catch (Throwable ignored) {
                }
            }
            if (ref.mDataCtrlHandleReasonToDefault != null) {
                ref.mDataCtrlHandleReasonToDefault.invoke(ctrl, ref.reasonPageChange);
                return;
            }
            if (receivers != null && ref.mDataCtrlHandleReceivers != null) {
                ref.mDataCtrlHandleReceivers.invoke(ctrl, receivers);
            }
            if (ref.mDataCtrlUpdateView != null) {
                ref.mDataCtrlUpdateView.invoke(ctrl, ref.reasonPageChange);
            }
        } catch (Throwable t) {
            Log.w(TAG, "[IslandNotice] refreshControllerForUserSwitch failed", t);
        }
    }

    // =========================================================================
    // 1. Bean 识别与左翼合并视图绑定
    // =========================================================================

    private static boolean isOurAtomBean(Object bean) {
        IslandReflect ref = islandRef;
        if (ref == null || bean == null) return false;
        try {
            Object id = ref.mBeanGetId.invoke(bean);
            return id instanceof String && ((String) id).startsWith(IslandNoticeConfig.ID_PREFIX);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isOurMergedBean(Object bean) {
        if (!isOurAtomBean(bean)) return false;
        GroupPayload p = parseGroupPayload(bean);
        return p != null && p.count >= 2;
    }

    private static GroupPayload parseGroupPayload(Object bean) {
        IslandReflect ref = islandRef;
        if (ref == null || bean == null || ref.mBeanGetBusinessFeature == null) return null;
        try {
            Object raw = ref.mBeanGetBusinessFeature.invoke(bean);
            if (!(raw instanceof String)) return null;
            return IslandNoticeConfig.decodeGroupPayload((String) raw);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readLeftMainBean(LinearLayout tpl) {
        IslandReflect ref = islandRef;
        if (ref == null || ref.fLeftMainBean == null || tpl == null) return null;
        try {
            return ref.fLeftMainBean.get(tpl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void clearLeftLastIcon(LinearLayout tpl) {
        IslandReflect ref = islandRef;
        if (ref == null || ref.fLeftLastIcon == null || tpl == null) return;
        try {
            ref.fLeftLastIcon.set(tpl, null);
        } catch (Throwable ignored) {
        }
    }

    private static void hideNativeLeftIcons(LinearLayout tpl) {
        IslandReflect ref = islandRef;
        if (ref == null || tpl == null) return;
        try {
            if (ref.fLeftImageSwitcher != null) {
                Object v = ref.fLeftImageSwitcher.get(tpl);
                if (v instanceof View) ((View) v).setVisibility(View.GONE);
            }
            if (ref.fLeftGenEffectView != null) {
                Object v = ref.fLeftGenEffectView.get(tpl);
                if (v instanceof View) ((View) v).setVisibility(View.GONE);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void restoreMergedLeftViewIfNeeded(LinearLayout tpl) {
        if (tpl == null) return;
        try {
            Object mainBean = readLeftMainBean(tpl);
            if (!isOurAtomBean(mainBean)) return;
            GroupPayload payload = parseGroupPayload(mainBean);
            if (payload == null || payload.count < 2) return;
            MultiNoticeLeftView mv = LEFT_MULTI_VIEWS.get(tpl);
            if (mv == null || mv.getVisibility() != View.VISIBLE || mv.isEmpty()) {
                applyMergedLeftView(tpl, mainBean, payload);
            } else {
                hideNativeLeftIcons(tpl);
            }
        } catch (Throwable t) {
            Log.w(TAG, "[IslandNotice] restoreMergedLeftViewIfNeeded failed", t);
        }
    }

    private static void applyMergedLeftView(LinearLayout tpl, Object bean, GroupPayload payload) throws Throwable {
        IslandReflect ref = islandRef;
        if (ref == null || tpl == null || bean == null || payload == null) return;

        Context ctx = tpl.getContext();
        float density = ctx.getResources().getDisplayMetrics().density;
        int defaultIconSize = readIntField(ref.fLeftDefaultIconSize, tpl, Math.round(20f * density));
        if (defaultIconSize <= 0) defaultIconSize = Math.round(20f * density);
        int defaultIconRadius = readIntField(ref.fLeftDefaultIconRoundSize, tpl, Math.round(6f * density));
        if (defaultIconRadius <= 0) defaultIconRadius = Math.round(6f * density);
        int iconPadding = readIntField(ref.fLeftIconPadding, tpl, Math.round(10f * density));
        int iconTextSpacing = readIntField(ref.fLeftIconTextSpacing, tpl, Math.round(4f * density));

        int baseState = 2;
        if (ref.fLeftAmbientState != null && ref.fAmbientBaseState != null) {
            Object amb = ref.fLeftAmbientState.get(tpl);
            if (amb != null) {
                baseState = ref.fAmbientBaseState.getInt(amb);
            }
        }
        boolean compactDual = (baseState == 3);

        int leftTpl = IslandNoticeConfig.LEFT_TEMPLATE_ICON;
        if (ref.mBeanGetLeftTemplate != null) {
            Object lt = ref.mBeanGetLeftTemplate.invoke(bean);
            if (lt instanceof Integer) leftTpl = (Integer) lt;
        }

        Icon icon1 = null;
        Object i1 = ref.mBeanGetLeftIcon.invoke(bean);
        if (i1 instanceof Icon) icon1 = (Icon) i1;
        if (icon1 == null && !payload.icon1Pkg.isEmpty()) {
            int uid1 = !payload.items.isEmpty() ? payload.items.get(0).userId : 0;
            icon1 = loadAppIconCached(ctx, payload.icon1Pkg, uid1);
        }

        Icon icon2 = null;
        if (ref.mBeanGetRightIcon != null) {
            Object i2 = ref.mBeanGetRightIcon.invoke(bean);
            if (i2 instanceof Icon) icon2 = (Icon) i2;
        }
        if (icon2 == null && !payload.icon2Pkg.isEmpty()) {
            int uid2 = (payload.icon2Idx >= 0 && payload.icon2Idx < payload.items.size())
                    ? payload.items.get(payload.icon2Idx).userId : 0;
            icon2 = loadAppIconCached(ctx, payload.icon2Pkg, uid2);
        }
        if (icon2 == null) icon2 = icon1;

        MultiNoticeLeftView mv = LEFT_MULTI_VIEWS.get(tpl);
        if (mv == null) {
            mv = new MultiNoticeLeftView(ctx);
            LEFT_MULTI_VIEWS.put(tpl, mv);
        }
        if (mv.getParent() != tpl) {
            if (mv.getParent() instanceof ViewGroup) {
                ((ViewGroup) mv.getParent()).removeView(mv);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.CENTER_VERTICAL;
            tpl.addView(mv, 0, lp);
        } else if (tpl.getChildAt(0) != mv) {
            tpl.removeView(mv);
            tpl.addView(mv, 0);
        }

        int extraCount = Math.max(0, payload.count - 2);
        boolean changed = mv.bind(ctx, icon1, icon2, extraCount, defaultIconSize, defaultIconRadius, compactDual);
        hideNativeLeftIcons(tpl);
        if (mv.getVisibility() != View.VISIBLE) {
            mv.setVisibility(View.VISIBLE);
            changed = true;
        }

        // 左翼文案同步：3+ 条（leftTemplate=101）或双岛态隐藏文字，2 条带标题（leftTemplate=1）保持 4dp 间距
        if (ref.fLeftTextSwitcher != null) {
            Object tsObj = ref.fLeftTextSwitcher.get(tpl);
            if (tsObj instanceof View) {
                View ts = (View) tsObj;
                if (leftTpl == IslandNoticeConfig.LEFT_TEMPLATE_ICON || compactDual) {
                    if (ts.getVisibility() != View.GONE) {
                        ts.setVisibility(View.GONE);
                        changed = true;
                    }
                } else {
                    ViewGroup.LayoutParams tlp = ts.getLayoutParams();
                    if (tlp instanceof ViewGroup.MarginLayoutParams) {
                        ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) tlp;
                        if (mlp.getMarginStart() != iconTextSpacing) {
                            mlp.setMarginStart(iconTextSpacing);
                            ts.setLayoutParams(mlp);
                            changed = true;
                        }
                    }
                }
            }
        }

        // 边距微调：双岛态收紧起点边距以贴合 64dp 上限；3+ 条合并态收紧为 8dp 以兼容左伸模式 246px 宽度上限
        int startPad;
        if (compactDual) {
            startPad = Math.round(6f * density);
        } else if (leftTpl == IslandNoticeConfig.LEFT_TEMPLATE_ICON && extraCount > 0) {
            startPad = Math.min(iconPadding, Math.round(8f * density));
        } else {
            startPad = iconPadding;
        }
        boolean rtl = tpl.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int padL = rtl ? 0 : startPad;
        int padR = rtl ? startPad : 0;
        if (tpl.getPaddingLeft() != padL || tpl.getPaddingRight() != padR) {
            tpl.setPadding(padL, tpl.getPaddingTop(), padR, tpl.getPaddingBottom());
            changed = true;
        }

        if (changed) {
            tpl.requestLayout();
        }
    }

    private static int readIntField(Field f, Object obj, int fallback) {
        if (f == null || obj == null) return fallback;
        try {
            return f.getInt(obj);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    // =========================================================================
    // 2. 左翼自定义视图：双图标叠层 + "+N" 药丸徽标
    // =========================================================================

    /**
     * 左翼合并视图：[双图标叠层 DualIconView] + [圆角药丸数量标记 "+N" TextView]。
     * - DualIconView 继承 View（非 TextView / 非 iv_menu_item），保持全彩不被反色；
     * - 数量标记 badgeView 为纯白加粗文字 + 半透磨砂白药丸底与微光描边，在新版原生纯黑底液态玻璃
     *   （默认 65% 黑底 / 35% 透明度）与原版黑底下均保持高对比度圆润通透观感，开启可选亮背景自动
     *   反相时由 IslandGlass 反色为深色药丸 + 黑色文字。
     */
    private static final class MultiNoticeLeftView extends LinearLayout {
        private final DualIconView dualIconView;
        private final TextView badgeView;
        private final GradientDrawable badgeBg;
        boolean suppressAnim;
        private int lastExtra = -1;
        private int lastIconSize = -1;
        private boolean lastCompact;

        MultiNoticeLeftView(Context ctx) {
            super(ctx);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setClipChildren(false);
            setClipToPadding(false);

            dualIconView = new DualIconView(ctx);
            addView(dualIconView, new LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            badgeBg = new GradientDrawable();
            badgeBg.setShape(GradientDrawable.RECTANGLE);
            badgeBg.setColor(Color.argb(52, 255, 255, 255));

            badgeView = new TextView(ctx);
            badgeView.setGravity(Gravity.CENTER);
            badgeView.setSingleLine(true);
            badgeView.setIncludeFontPadding(false);
            badgeView.setTextColor(Color.WHITE);
            badgeView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            badgeView.setBackground(badgeBg);
            badgeView.setVisibility(GONE);
            addView(badgeView, new LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        boolean bind(Context ctx, Icon icon1, Icon icon2, int extraCount,
                     int baseIconSize, int baseIconRadius, boolean compactDual) {
            int effSize = compactDual ? Math.max(16, Math.round(baseIconSize * 0.90f)) : baseIconSize;
            int effRadius = compactDual ? Math.max(4, Math.round(baseIconRadius * 0.90f)) : baseIconRadius;
            boolean changed = dualIconView.bind(ctx, icon1, icon2, effSize, effRadius, compactDual);

            if (extraCount != lastExtra || effSize != lastIconSize || compactDual != lastCompact) {
                lastExtra = extraCount;
                lastIconSize = effSize;
                lastCompact = compactDual;
                changed = true;

                if (extraCount > 0) {
                    String label = extraCount > 99 ? "+99" : ("+" + extraCount);
                    badgeView.setText(label);
                    int pillH = Math.max(16, Math.round(effSize * 0.90f));
                    int minW = Math.max(pillH, Math.round(effSize * (compactDual ? 0.96f : 1.00f)));
                    int padH = Math.max(4, Math.round(effSize * (compactDual ? 0.16f : 0.20f)));
                    int gap = Math.max(3, Math.round(effSize * (compactDual ? 0.12f : 0.17f)));
                    int strokeW = Math.max(1, Math.round(effSize * 0.04f));
                    badgeBg.setCornerRadius(pillH / 2f);
                    badgeBg.setStroke(strokeW, Color.argb(48, 255, 255, 255));
                    badgeView.setTextSize(TypedValue.COMPLEX_UNIT_PX, effSize * (compactDual ? 0.48f : 0.51f));
                    badgeView.setMinWidth(minW);
                    badgeView.setMinimumWidth(minW);
                    badgeView.setPadding(padH, 0, padH, 0);
                    LayoutParams blp = (LayoutParams) badgeView.getLayoutParams();
                    blp.height = pillH;
                    blp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                    blp.setMarginStart(gap);
                    badgeView.setLayoutParams(blp);
                    badgeView.setVisibility(VISIBLE);
                } else {
                    badgeView.setVisibility(GONE);
                }
            }
            return changed;
        }

        boolean isEmpty() {
            return dualIconView.isEmpty();
        }

        void clearAndHide() {
            setVisibility(GONE);
            dualIconView.clear();
            badgeView.setVisibility(GONE);
            lastExtra = -1;
            lastIconSize = -1;
        }
    }

    /**
     * 高清双图标叠层绘制视图：
     * 仅在 bind 时离线合成原生分辨率 ARGB_8888 位图（onDraw 零分配、硬件加速直接 drawBitmap）；
     * 两枚 20dp 圆角图标以精致 22% 叠层排布，并在前景图标外缘用 PorterDuff.Mode.CLEAR 挖出 1.5dp 透明缝隙，
     * 无论纯黑底液态玻璃或原版黑底都能自然透出底层材质、边缘利落不糊。
     */
    private static final class DualIconView extends View {
        private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private Bitmap cachedBmp;
        private Icon lastIcon1;
        private Icon lastIcon2;
        private int lastSize = -1;
        private int lastRadius = -1;
        private boolean lastCompact;
        private boolean lastRtl;
        private int outW;
        private int outH;
        private int frontLeftPx;
        private int frontSizePx;

        DualIconView(Context ctx) {
            super(ctx);
        }

        boolean bind(Context ctx, Icon icon1, Icon icon2, int iconSize, int iconRadius, boolean compact) {
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            if (cachedBmp != null
                    && lastSize == iconSize
                    && lastRadius == iconRadius
                    && lastCompact == compact
                    && lastRtl == rtl
                    && sameIcon(lastIcon1, icon1)
                    && sameIcon(lastIcon2, icon2)) {
                return false;
            }
            lastIcon1 = icon1;
            lastIcon2 = icon2;
            lastSize = iconSize;
            lastRadius = iconRadius;
            lastCompact = compact;
            lastRtl = rtl;

            int stride = Math.max(8, Math.round(iconSize * (compact ? 0.65f : 0.72f)));
            int w = iconSize + stride;
            int h = iconSize;
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);

            float frontLeft = rtl ? stride : 0f;
            float backLeft = rtl ? 0f : stride;
            float r = Math.min(iconRadius, iconSize / 2f);
            float cutout = Math.max(2f, iconSize * 0.08f);
            float strokeW = Math.max(1.5f, iconSize * 0.03f);

            Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(strokeW);
            strokePaint.setColor(Color.argb(52, 255, 255, 255));

            // 1. 先绘制后层图标（第 2 条通知/应用）
            drawRoundedIcon(c, ctx, icon2, backLeft, 0f, iconSize, r, strokePaint, strokeW);

            // 2. 用透明挖空在前层图标外圈裁出 1.5dp 缝隙，清晰区分两枚图标重叠边界
            Paint clearPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            clearPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
            RectF cutRect = new RectF(
                    frontLeft - cutout, -cutout,
                    frontLeft + iconSize + cutout, iconSize + cutout);
            c.drawRoundRect(cutRect, r + cutout * 0.6f, r + cutout * 0.6f, clearPaint);

            // 3. 再绘制前层图标（最新通知）
            drawRoundedIcon(c, ctx, icon1, frontLeft, 0f, iconSize, r, strokePaint, strokeW);

            cachedBmp = out;
            frontLeftPx = Math.round(frontLeft);
            frontSizePx = iconSize;
            boolean sizeChanged = (outW != w || outH != h);
            outW = w;
            outH = h;
            if (sizeChanged) {
                requestLayout();
            }
            invalidate();
            return true;
        }

        private static void drawRoundedIcon(
                Canvas c, Context ctx, Icon icon, float left, float top,
                int size, float radius, Paint strokePaint, float strokeW) {
            RectF rect = new RectF(left, top, left + size, top + size);
            int save = c.save();
            Path clip = new Path();
            clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
            c.clipPath(clip);

            boolean drew = false;
            if (icon != null) {
                try {
                    Drawable d = icon.loadDrawable(ctx);
                    if (d != null) {
                        int iw = d.getIntrinsicWidth();
                        int ih = d.getIntrinsicHeight();
                        if (iw > 0 && ih > 0 && iw != ih) {
                            float scale = Math.max((float) size / iw, (float) size / ih);
                            int dw = Math.round(iw * scale);
                            int dh = Math.round(ih * scale);
                            int dx = Math.round(left + (size - dw) * 0.5f);
                            int dy = Math.round(top + (size - dh) * 0.5f);
                            d.setBounds(dx, dy, dx + dw, dy + dh);
                        } else {
                            d.setBounds(Math.round(left), Math.round(top),
                                    Math.round(left) + size, Math.round(top) + size);
                        }
                        d.draw(c);
                        drew = true;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (!drew) {
                Paint fallback = new Paint(Paint.ANTI_ALIAS_FLAG);
                fallback.setColor(Color.argb(90, 255, 255, 255));
                c.drawRect(rect, fallback);
            }
            c.restoreToCount(save);

            float half = strokeW * 0.5f;
            RectF sr = new RectF(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half);
            c.drawRoundRect(sr, Math.max(0f, radius - half), Math.max(0f, radius - half), strokePaint);
        }

        private static boolean sameIcon(Icon a, Icon b) {
            if (a == b) return true;
            if (a == null || b == null) return false;
            try {
                if (a.getType() == b.getType()
                        && (a.getType() == Icon.TYPE_BITMAP || a.getType() == Icon.TYPE_ADAPTIVE_BITMAP)) {
                    Bitmap ba = getIconBitmap(a);
                    Bitmap bb = getIconBitmap(b);
                    if (ba != null && bb != null) return ba.sameAs(bb);
                }
            } catch (Throwable ignored) {
            }
            return false;
        }

        private static volatile Method mIconGetBitmap;
        private static volatile boolean iconGetBitmapResolved;

        private static Bitmap getIconBitmap(Icon icon) {
            try {
                if (!iconGetBitmapResolved) {
                    iconGetBitmapResolved = true;
                    mIconGetBitmap = IslandNoticeConfig.findMethod(Icon.class, "getBitmap");
                }
                Method m = mIconGetBitmap;
                if (m == null) return null;
                Object o = m.invoke(icon);
                return o instanceof Bitmap ? (Bitmap) o : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        boolean isEmpty() {
            Bitmap b = cachedBmp;
            return b == null || b.isRecycled() || outW <= 0 || outH <= 0;
        }

        void clear() {
            cachedBmp = null;
            lastIcon1 = null;
            lastIcon2 = null;
            lastSize = -1;
            outW = 0;
            outH = 0;
            frontLeftPx = 0;
            frontSizePx = 0;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(
                    resolveSize(outW, widthMeasureSpec),
                    resolveSize(outH, heightMeasureSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Bitmap b = cachedBmp;
            if (b != null && !b.isRecycled()) {
                canvas.drawBitmap(b, 0f, 0f, bmpPaint);
            }
        }
    }

    // =========================================================================
    // 3. 单条 / 多条合并详情大卡渲染与点击跳转
    // =========================================================================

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
        long whenMs = 0L;

        if (ref.mBeanGetSourcePkg != null) {
            Object p = ref.mBeanGetSourcePkg.invoke(bean);
            if (p instanceof String) pkg = (String) p;
        }
        if (ref.mBeanGetTimestamp != null) {
            Object ts = ref.mBeanGetTimestamp.invoke(bean);
            if (ts instanceof Long) whenMs = (Long) ts;
        }

        GroupPayload payload = parseGroupPayload(bean);
        Icon leftIcon = null;
        Object iconObj = ref.mBeanGetLeftIcon.invoke(bean);
        if (iconObj instanceof Icon) {
            leftIcon = (Icon) iconObj;
        }
        Icon rightIcon = null;
        if (ref.mBeanGetRightIcon != null) {
            Object rIconObj = ref.mBeanGetRightIcon.invoke(bean);
            if (rIconObj instanceof Icon) {
                rightIcon = (Icon) rIconObj;
            }
        }

        PendingIntent clickPi = null;
        Object piObj = ref.mBeanGetClickResp.invoke(bean);
        if (piObj instanceof PendingIntent) {
            clickPi = (PendingIntent) piObj;
        }
        PendingIntent secondPi = null;
        if (ref.mBeanGetRightButtonPi != null) {
            Object pi2 = ref.mBeanGetRightButtonPi.invoke(bean);
            if (pi2 instanceof PendingIntent) {
                secondPi = (PendingIntent) pi2;
            }
        }

        View card;
        int count = payload != null ? payload.count : 1;
        if (payload != null && payload.count >= 2 && !payload.items.isEmpty()) {
            card = buildMultiBigCardView(ctx, payload, leftIcon, rightIcon, clickPi, secondPi);
        } else {
            String appName = payload != null ? payload.appName : "";
            String title = payload != null ? payload.title : "";
            String body = payload != null ? payload.body : "";
            if (payload != null && payload.whenMs > 0L) whenMs = payload.whenMs;
            if (payload != null && !payload.pkg.isEmpty()) pkg = payload.pkg;

            if (title.isEmpty() && body.isEmpty() && ref.mBeanGetRightContent != null) {
                Object rc = ref.mBeanGetRightContent.invoke(bean);
                if (rc != null) title = rc.toString();
            }
            if (appName.isEmpty()) {
                appName = resolveAppLabel(ctx, pkg);
            }
            card = buildBigCardView(ctx, leftIcon, appName, title, body, whenMs, clickPi);
        }

        ref.mCapsuleSetContentView.invoke(capsuleContentView, card);
        Log.i(TAG, "[IslandNotice] renderBigCard id=" + id + " count=" + count + " pkg=" + pkg);
    }

    /**
     * 多条合并通知展开大卡：展示最新 3~4 条通知列表（应用图标、标题、时间、应用名/正文摘要），
     * 每条支持独立点击跳转对应通知/应用，全透明底托无缝透出纯黑底液态玻璃 / 原版黑底。
     */
    private static View buildMultiBigCardView(
            Context ctx,
            GroupPayload payload,
            Icon primaryIcon,
            Icon secondaryIcon,
            PendingIntent primaryPi,
            PendingIntent secondaryPi) {
        float density = ctx.getResources().getDisplayMetrics().density;
        int padH = Math.round(16f * density);
        int padTop = Math.round(12f * density);
        int padBottom = Math.round(12f * density);
        int rowIconSize = Math.round(34f * density);
        int rowIconRadius = Math.round(8.5f * density);
        int rowIconGap = Math.round(11f * density);

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.TRANSPARENT);
        root.setPadding(padH, padTop, padH, padBottom);
        root.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // 顶部摘要栏：总条数 + 超出展示数时的 "+N" 提示
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = Math.round(8f * density);
        root.addView(header, hlp);

        boolean zh = "zh".equalsIgnoreCase(Locale.getDefault().getLanguage());
        TextView tvHeader = new TextView(ctx);
        tvHeader.setText(zh ? (payload.count + " 条通知") : (payload.count + " notifications"));
        tvHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tvHeader.setTextColor(Color.argb(195, 255, 255, 255));
        tvHeader.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvHeader.setSingleLine(true);
        header.addView(tvHeader, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        int hiddenMore = payload.count - payload.items.size();
        if (hiddenMore > 0) {
            TextView tvMore = new TextView(ctx);
            tvMore.setText(zh ? ("还有 " + hiddenMore + " 条") : ("+" + hiddenMore + " more"));
            tvMore.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            tvMore.setTextColor(Color.argb(175, 255, 255, 255));
            tvMore.setSingleLine(true);
            header.addView(tvMore, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // 通知列表项（最多 4 条，最新置顶）
        for (int i = 0; i < payload.items.size(); i++) {
            CardItem item = payload.items.get(i);
            if (i > 0) {
                View divider = new View(ctx);
                divider.setBackgroundColor(Color.argb(40, 255, 255, 255));
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(0.6f * density)));
                dlp.setMarginStart(rowIconSize + rowIconGap);
                root.addView(divider, dlp);
            }

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundColor(Color.TRANSPARENT);
            row.setPadding(0, Math.round(7f * density), 0, Math.round(7f * density));
            row.setClickable(true);
            row.setFocusable(true);
            root.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            Icon rowIcon;
            if (i == 0 && primaryIcon != null) {
                rowIcon = primaryIcon;
            } else if (i == payload.icon2Idx && secondaryIcon != null) {
                rowIcon = secondaryIcon;
            } else {
                rowIcon = loadAppIconCached(ctx, item.pkg, item.userId);
                if (rowIcon == null) rowIcon = primaryIcon;
            }

            if (rowIcon != null) {
                ImageView iv = new ImageView(ctx);
                if (i == 0) {
                    iv.setTag(MONET_PRIMARY_TAG);
                }
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setImageIcon(rowIcon);
                iv.setClipToOutline(true);
                iv.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), rowIconRadius);
                    }
                });
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(rowIconSize, rowIconSize);
                ilp.setMarginEnd(rowIconGap);
                row.addView(iv, ilp);
            }

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            row.addView(col, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            String appLabel = item.appName.isEmpty() ? resolveAppLabel(ctx, item.pkg) : item.appName;
            String headTitle = !item.title.isEmpty() ? item.title : appLabel;
            String bodySingle = IslandNoticeConfig.cleanSingleLine(item.body);
            String subLine;
            if (!item.title.isEmpty() && !bodySingle.isEmpty()) {
                boolean showAppPrefix = !appLabel.isEmpty()
                        && !appLabel.equals(item.title)
                        && !appLabel.equals(item.pkg);
                subLine = showAppPrefix ? (appLabel + " · " + bodySingle) : bodySingle;
            } else if (!bodySingle.isEmpty()) {
                subLine = bodySingle;
            } else {
                subLine = appLabel.equals(headTitle) ? "" : appLabel;
            }

            LinearLayout topLine = new LinearLayout(ctx);
            topLine.setOrientation(LinearLayout.HORIZONTAL);
            topLine.setGravity(Gravity.CENTER_VERTICAL);
            col.addView(topLine, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView tvTitle = new TextView(ctx);
            tvTitle.setText(headTitle);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tvTitle.setTextColor(Color.WHITE);
            tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tvTitle.setSingleLine(true);
            tvTitle.setEllipsize(TextUtils.TruncateAt.END);
            topLine.addView(tvTitle, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            String timeStr = formatTime(item.whenMs);
            if (!timeStr.isEmpty()) {
                TextView tvTime = new TextView(ctx);
                tvTime.setText(timeStr);
                tvTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                tvTime.setTextColor(Color.argb(175, 255, 255, 255));
                tvTime.setSingleLine(true);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tlp.setMarginStart(Math.round(8f * density));
                topLine.addView(tvTime, tlp);
            }

            if (!subLine.isEmpty()) {
                TextView tvSub = new TextView(ctx);
                tvSub.setText(subLine);
                tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                tvSub.setTextColor(Color.argb(220, 255, 255, 255));
                tvSub.setMaxLines(i == 0 ? 2 : 1);
                tvSub.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                slp.topMargin = Math.round(1.5f * density);
                col.addView(tvSub, slp);
            }

            final int idx = i;
            final String rowPkg = item.pkg;
            final int rowUserId = item.userId;
            row.setOnClickListener(v -> {
                PendingIntent target;
                if (idx == 0) {
                    target = primaryPi != null ? primaryPi : buildLaunchPendingIntent(v.getContext(), rowPkg, rowUserId);
                } else if (idx == 1 && secondaryPi != null) {
                    target = secondaryPi;
                } else {
                    target = buildLaunchPendingIntent(v.getContext(), rowPkg, rowUserId);
                    if (target == null) target = primaryPi;
                }
                onBigCardClicked(v.getContext(), target);
            });
        }

        return root;
    }

    private static PendingIntent buildLaunchPendingIntent(Context ctx, String pkg, int userId) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return null;
        try {
            Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch == null) return null;
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
            int reqCode = (IslandNoticeConfig.GROUP_ISLAND_ID + ":" + pkg + ":" + userId).hashCode();
            if (userId > 0) {
                try {
                    UserHandle user = IslandNoticeConfig.userHandleOf(userId);
                    if (user != null) {
                        if (!getActivityAsUserResolved) {
                            getActivityAsUserResolved = true;
                            mGetActivityAsUser = IslandNoticeConfig.findMethod(
                                    PendingIntent.class, "getActivityAsUser",
                                    Context.class, int.class, Intent.class, int.class, Bundle.class, UserHandle.class);
                        }
                        if (mGetActivityAsUser != null) {
                            Object res = mGetActivityAsUser.invoke(null, ctx, reqCode, launch, flags, null, user);
                            if (res instanceof PendingIntent) return (PendingIntent) res;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return PendingIntent.getActivity(ctx, reqCode, launch, flags);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 构建原生轻量通知详情大卡。
     * - 根背景完全透明，透出 DynamicCapsuleContainer 自身的纯黑底液态玻璃 / 原版黑底圆角容器；
     * - 全部 TextView 使用高对比白色系文字，在 65% 黑底液态玻璃与原版黑底下清晰可读，开启可选亮背景
     *   自动反相时由 IslandGlass 自动反色为深色文字；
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
            iv.setTag(MONET_PRIMARY_TAG);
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
        tvApp.setTextColor(Color.argb(195, 255, 255, 255));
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
            tvTime.setTextColor(Color.argb(175, 255, 255, 255));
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
            tvBody.setTextColor(Color.argb(225, 255, 255, 255));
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
    // 4. :island 进程本地图标/标签缓存与日志工具
    // =========================================================================

    private static Icon loadAppIconCached(Context ctx, String pkg, int userId) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return null;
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
        return null;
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

    private static Handler getMainHandler() {
        Handler h = mainHandler;
        if (h != null) return h;
        Looper ml = Looper.getMainLooper();
        if (ml == null) return null;
        h = new Handler(ml);
        mainHandler = h;
        return h;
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

    private static String formatTime(long whenMs) {
        if (whenMs <= 0L) return "";
        try {
            return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(whenMs));
        } catch (Throwable ignored) {
            return "";
        }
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
