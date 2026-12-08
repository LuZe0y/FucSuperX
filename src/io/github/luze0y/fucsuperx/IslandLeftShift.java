package io.github.luze0y.fucsuperx;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewGroup;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * 原子岛胶囊向摄像头左侧伸展（仅运行在 com.vivo.systemuiplugin:island 进程，独立于液态玻璃总开关）。
 *
 * 键（远程偏好 / persist.land.*）：
 *   island_left_shift  auto=跟随状态栏右侧时间（默认，sb_capsule=1 && sb_capsule_clock_hide=1）
 *                      on=始终向左侧伸展
 *                      off=保持原生居中
 *
 * 支持运行期热切换：关闭时立即还原右翼内边距、translationX、TouchDelegate、居中 bounds 与状态栏避让偏移。
 */
final class IslandLeftShift {
    static final String PROP_MODE = "persist.land.island_left_shift";
    static final String MODE_AUTO = "auto";
    static final String MODE_ON = "on";
    static final String MODE_OFF = "off";

    private static final String TAG = "FucSuperX";
    private static final String ANIMATOR = "com.vivo.island.animation.ContainerAnimatorCommon";
    private static final String LEFT_TPL_BASE = "com.vivo.island.template.AtomMainIslandLeftTemplateBase";
    private static final String RIGHT_TPL_BASE = "com.vivo.island.template.AtomMainIslandRightTemplateBase";
    private static final String NOTIFY_HELPER = "com.vivo.island.utils.IslandNotifyHelper";
    private static final String DISPLAY_CTRL = "com.vivo.island.data.AtomIslandDisplayController";
    private static final String STATE_CTRL = "com.vivo.island.state.DynamicCapsuleStateController";
    private static final String AMBIENT_STATE = "com.vivo.island.state.IslandAmbientState";
    private static final String CAPSULE_BOUNDARY = "com.vivo.island.widget.CapsuleBoundary";
    private static final String CAPSULE_CONTENT_VIEW = "com.vivo.island.view.CapsuleContentView";

    private final XposedModule module;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean subscribed;
    private volatile boolean enabled;
    private volatile boolean debug;

    private final Set<View> containers = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final Map<Object, Boolean> animRightOnLeft = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<View, Integer> savedRightPadR = Collections.synchronizedMap(new WeakHashMap<>());
    private volatile WeakReference<Object> lastNotifyHelper = new WeakReference<>(null);
    private volatile boolean wasAvoidShifted;
    private volatile int lastLeftWingW;
    private volatile int lastLeftWingState;
    private volatile int lastRightCap;
    private volatile float lastMaxLeftSpan;
    private volatile float lastCapPad;
    private volatile float lastSubW;
    private int lastRelayoutKey;
    private int relayoutRetries;

    // 反射缓存（onPluginLoader 一次性初始化）
    private Field fContainer, fMainCapsule, fCapSub;
    private Field fLsMainBounds, fLsSubBounds, fLsAlignToLeft, fLsCenterCutout, fLsCapsuleHeight,
            fLsCapPadding, fLsSidePadding, fLsCapLeft, fLsCapRight, fLsTouchDelegates, fLsAppToIsland;
    private Field fCbLeft, fCbRight, fCbXOffset, fCbAnchorX;
    private Method mCbGetLeftBounds, mCbGetRealExpansion;
    private Method mCapGetDisplayBounds, mCapGetTargetBounds;
    private Field fContentVisAmount;
    private Method mContentSetVisAmount;
    private Method mTdClear, mTdAdd, mIsDuringAppToIsland, mRequestContentUpdate;
    private Method mUpdateAppearance, mUpdateTouchRect, mAvoidance;
    private Field fTplCenterCutout, fTplAmbientState, fAmbientBaseState;
    private Method mBeanGetId;
    private Field fNotifyListener, fNotifyAnim, fNotifyCtx, fAmbientReason;
    private Method mAnimGetFinalMain, mAnimGetMain, mListenerOnWidthChanged;
    private Method mScGetInstance, mScGetState, mDcGetInstance, mDcGetAmbient, mDcGetMainIsland;
    private int reasonQsDrag = 21, reasonNcDrag = 22;

    IslandLeftShift(XposedModule module) {
        this.module = module;
        this.enabled = readEnabled();
        this.debug = readDebug();
    }

    void onPluginLoader(ClassLoader cl) throws Throwable {
        ensureSubscribed();

        Class<?> cac = Class.forName(ANIMATOR, false, cl);
        Class<?> cbCls = Class.forName(CAPSULE_BOUNDARY, false, cl);
        Class<?> ccvCls = Class.forName(CAPSULE_CONTENT_VIEW, false, cl);

        fContainer = findField(cac, "mContainer");
        fMainCapsule = findField(cac, "mMainCapsule");
        fCapSub = findField(cac, "mCapContentSub");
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

        // 0. ContainerAnimatorCommon 构造器与 drawBounds（注册容器 & 应用收回动画期间同步右翼）
        for (Constructor<?> k : cac.getDeclaredConstructors()) {
            module.hook(k).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                registerContainer(chain.getThisObject());
                return r;
            });
        }
        Method drawBounds = findMethod(cac, "drawBounds", Canvas.class);
        if (drawBounds != null) {
            module.hook(drawBounds).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                syncDuringAppAnim(chain.getThisObject());
                return chain.proceed();
            });
        }

        // 1. calculateBounds(CapsuleBoundary, CapsuleBoundary, int)
        Method calcBounds = findMethod(cac, "calculateBounds", cbCls, cbCls, int.class);
        if (calcBounds != null) {
            module.hook(calcBounds).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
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
        mUpdateAppearance = updateApp;
        if (updateApp != null) {
            module.hook(updateApp).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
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
        mUpdateTouchRect = updateTouch;
        if (updateTouch != null) {
            module.hook(updateTouch).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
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
            module.hook(mLeftMeasure).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (!(chain.getThisObject() instanceof View) || !(chain.getArg(0) instanceof Integer)) {
                    return chain.proceed();
                }
                View v = (View) chain.getThisObject();
                int orig = (Integer) chain.getArg(0);
                int adj = enabled ? tightenWingMeasureSpec(v, orig, true) : orig;
                Object r = adj != orig ? chain.proceed(new Object[]{adj, chain.getArg(1)}) : chain.proceed();
                int st = enabled ? wingLeftShiftState(v) : 0;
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
            module.hook(mRightMeasure).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (!(chain.getThisObject() instanceof View) || !(chain.getArg(0) instanceof Integer)) {
                    return chain.proceed();
                }
                View v = (View) chain.getThisObject();
                boolean eligible = enabled && wingLeftShiftState(v) != 0;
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
            mAvoidance = avoid;
            if (avoid != null) {
                module.hook(avoid).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object self = chain.getThisObject();
                    if (self != null) lastNotifyHelper = new WeakReference<>(self);
                    if (!enabled && !wasAvoidShifted) return chain.proceed();
                    try {
                        if (handleLeftShiftAvoidance(self)) return null;
                    } catch (Throwable t) {
                        warn("left-shift avoidance failed, fallback", t);
                    }
                    return chain.proceed();
                });
            }
        } catch (Throwable t) {
            warn("left-shift avoidance hook failed", t);
        }
        info("island left-shift hooks installed (mode=" + readMode() + ", enabled=" + enabled + ")");
    }

    private void ensureSubscribed() {
        if (subscribed) return;
        subscribed = true;
        Conf.subscribe(this::onConfChanged);
    }

    private void onConfChanged(String key) {
        if (key == null) return;
        if ("island_glass_debug".equals(key)) {
            debug = readDebug();
            return;
        }
        if ("island_left_shift".equals(key)
                || "island_glass_transparency".equals(key)
                || key.startsWith("sb_capsule")) {
            boolean want = readEnabled();
            if (want != enabled) {
                boolean turningOff = !want;
                enabled = want;
                info("island left-shift -> " + want + " (mode=" + readMode() + ")");
                refreshContainers(turningOff);
            }
        }
    }

    private static String readMode() {
        String m = Conf.get(PROP_MODE, MODE_AUTO).trim();
        if (MODE_ON.equalsIgnoreCase(m)) return MODE_ON;
        if (MODE_OFF.equalsIgnoreCase(m)) return MODE_OFF;
        return MODE_AUTO;
    }

    private static boolean readEnabled() {
        String mode = readMode();
        if (MODE_ON.equals(mode)) return true;
        if (MODE_OFF.equals(mode)) return false;
        return !"0".equals(Conf.get("persist.land.sb_capsule", "1").trim())
                && "1".equals(Conf.get("persist.land.sb_capsule_clock_hide", "0").trim());
    }

    private static boolean readDebug() {
        return "1".equals(Conf.get("persist.land.island_glass_debug", "0").trim());
    }

    private void registerContainer(Object anim) {
        if (anim == null || fContainer == null) return;
        try {
            Object c = fContainer.get(anim);
            if (c instanceof View) containers.add((View) c);
        } catch (Throwable ignored) {
        }
    }

    private void refreshContainers(boolean turningOff) {
        lastRelayoutKey = 0;
        relayoutRetries = 0;
        lastRightCap = 0;
        View[] views;
        synchronized (containers) {
            views = containers.toArray(new View[0]);
        }
        if (turningOff) {
            mainHandler.post(this::restoreAllRightWingPadding);
        }
        for (View c : views) {
            if (c == null) continue;
            c.post(() -> {
                try {
                    Object anim = readField(c, "mContainerAnimator");
                    if (turningOff && anim != null) {
                        restoreContainerState(anim, c);
                    }
                    if (anim != null) requestWingRelayout(anim);
                    Method req = mRequestContentUpdate;
                    if (req == null) req = mRequestContentUpdate = findMethod(c.getClass(), "requestContentUpdate");
                    if (req != null) req.invoke(c);
                    if (turningOff && anim != null) {
                        if (mUpdateAppearance != null) mUpdateAppearance.invoke(anim);
                        if (mUpdateTouchRect != null) mUpdateTouchRect.invoke(anim);
                    }
                    c.invalidate();
                } catch (Throwable t) {
                    warn("left-shift live refresh failed", t);
                }
            });
        }
        mainHandler.post(() -> {
            Object helper = lastNotifyHelper.get();
            if (helper != null && mAvoidance != null) {
                try {
                    mAvoidance.invoke(helper);
                } catch (Throwable t) {
                    warn("left-shift avoidance refresh failed", t);
                }
            }
        });
    }

    /** 关闭左伸时，立即还原右翼位移、TouchDelegate 与状态标记，由后续原生 calculateBounds 恢复居中。 */
    private void restoreContainerState(Object anim, View container) {
        animRightOnLeft.put(anim, Boolean.FALSE);
        try {
            Object rv = fLsCapRight == null ? null : fLsCapRight.get(anim);
            if (rv instanceof View) {
                View rightV = (View) rv;
                if (rightV.getTranslationX() != 0f) rightV.setTranslationX(0f);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (fLsTouchDelegates != null) {
                Object td = fLsTouchDelegates.get(anim);
                if (td != null) {
                    if (mTdClear == null) mTdClear = findMethod(td.getClass(), "clear");
                    if (mTdClear != null) mTdClear.invoke(td);
                }
            }
            container.setTouchDelegate(null);
        } catch (Throwable ignored) {
        }
    }

    private void restoreAllRightWingPadding() {
        View[] views;
        synchronized (savedRightPadR) {
            if (savedRightPadR.isEmpty()) return;
            views = savedRightPadR.keySet().toArray(new View[0]);
        }
        for (View v : views) {
            if (v == null) continue;
            Integer origR = savedRightPadR.remove(v);
            if (origR != null && v.getPaddingRight() != origR) {
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), origR, v.getPaddingBottom());
                v.requestLayout();
            }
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

    private boolean shouldLeftShift(Object anim) throws IllegalAccessException {
        if (!enabled) return false;
        Object cObj = fContainer.get(anim);
        if (!(cObj instanceof View)) return false;
        View c = (View) cObj;
        containers.add(c);
        if (c.getWidth() <= 0) return false;
        if (c.getResources().getConfiguration().orientation != Configuration.ORIENTATION_PORTRAIT) return false;
        if (c.getLayoutDirection() != View.LAYOUT_DIRECTION_LTR) return false;
        return !fLsAlignToLeft.getBoolean(anim);
    }

    private void applyLeftShiftBounds(Object anim, Object main, Object sub, int state) throws IllegalAccessException {
        Object cObj = fContainer.get(anim);
        if (cObj instanceof View) containers.add((View) cObj);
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

    private void syncDuringAppAnim(Object anim) {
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
        if (!enabled || !portrait || !ltr) tx = 0f;
        wasAvoidShifted = Math.abs(tx) > 0.5f;

        Object mainBean = mDcGetMainIsland.invoke(dc);
        String id = "";
        if (mainBean != null) {
            if (mBeanGetId == null) mBeanGetId = findMethod(mainBean.getClass(), "getId");
            Object idObj = mBeanGetId == null ? null : mBeanGetId.invoke(mainBean);
            if (idObj != null) id = idObj.toString();
        }
        mListenerOnWidthChanged.invoke(listener, width, tx, id);
        if (debug) Log.i(TAG, "[diag] left-shift avoidance state=" + state + " w=" + width + " tx=" + tx + " [" + leftB + "," + rightB + "]");
        return true;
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

    private void info(String s) {
        Log.i(TAG, s);
        try { module.log(Log.INFO, TAG, s); } catch (Throwable ignored) { }
    }

    private void warn(String s, Throwable t) {
        Log.w(TAG, s, t);
        try { module.log(Log.WARN, TAG, s, t); } catch (Throwable ignored) { }
    }
}
