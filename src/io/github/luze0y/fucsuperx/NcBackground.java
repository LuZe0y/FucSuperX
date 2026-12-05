package io.github.luze0y.fucsuperx;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/** 通知中心底图，可与控制中心共用。 */
final class NcBackground {
    private static final String TAG = "FucSuperX";
    private static final String PHONE = "com.vivo.systemui.statusbar.phone.";
    private static final String BG_PKG = "com.vivo.systemui.statusbar.panel.background.";
    private static final String SHADE = "com.android.systemui.shade.";
    private static final String CONTROL_CENTER_WINDOW =
            "com.vivo.systemuiplugin.systemui.vivoqscenter.QSCenterWindowView";
    private static final int CONTROL_CENTER = 2;
    private static final int SHADE_STATE = 0;
    private static final int HOME_TASK = 2;
    private static final float DEPTH_SCALE_EXTRA = 0.045f;
    private static final int HORIZON_NONE = 0;
    private static final int HORIZON_TO_NC = 1;
    private static final int HORIZON_TO_CC = 2;
    private static final int HORIZON_STAY_NC = 3;
    private static final int HORIZON_STAY_CC = 4;
    private static final int BACKDROP_NONE = 0;
    private static final int BACKDROP_FULL = 1;
    private static final int BACKDROP_BLEND = 2;
    private static final long CC_HANDOFF_TIMEOUT_MS = 120L;
    private static final long CC_HANDOFF_FADE_MS = 48L;

    private record Source(String mode, String image) {
        static Source read() {
            String mode = Conf.get(NcBackgroundImage.MODE, NcBackgroundImage.SYSTEM);
            if (NcBackgroundImage.WALLPAPER.equals(mode)) return new Source(mode, null);
            if (NcBackgroundImage.CUSTOM.equals(mode)) {
                String image = NcBackgroundImage.file(Conf.get(NcBackgroundImage.IMAGE, ""));
                if (image != null) return new Source(mode, image);
            }
            return new Source(NcBackgroundImage.SYSTEM, null);
        }
    }

    private final XposedModule module;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WeakReference<FrameLayout> panelHolder = new WeakReference<>(null);
    private WeakReference<FrameLayout> shade = new WeakReference<>(null);
    private WeakReference<BackgroundLayer> layer = new WeakReference<>(null);
    private WeakReference<Object> npvcRef = new WeakReference<>(null);
    private WeakReference<Object> holderControllerRef = new WeakReference<>(null);
    private WeakReference<View> qsCenterViewRef = new WeakReference<>(null);
    private WeakReference<View> watchedHolder = new WeakReference<>(null);
    private volatile Source source = Source.read();
    private Drawable drawable;
    private Method getViewRoot;
    private Field barField;
    private Field holderBgField;
    private Field bgContainerField;
    private Field qsCenterViewField;
    private Field notiSlideStateField;
    private Field superQsSlideStateField;
    private Method bgUpdateAlphaMethod;
    private Method bgMaxBlurRadiusMethod;
    private Method viewGetBlurGeometryMethod;
    private Field blurGeoRadiusField;
    private Field blurGeoStyleField;
    private Field blurGeoUseNpuField;
    private Field blurGeoDarkenField;
    private Method getSupportNpuBlurMethod;
    private Field npuBlurRadiusGainField;
    private Method getPerformanceLevelMethod;
    private boolean npuObserved;
    private boolean lastObservedUseNpu;
    private NcGlassBackdrop glassBackdrop;
    private PanelDarkGlass darkGlass;
    private volatile int request;
    private volatile boolean portrait;
    private boolean loading, listening, syncControlCenter;
    private boolean horizonSwitching, verticalSwitching;
    private boolean horizonEnding, horizonEndToNc;
    private boolean ccHandoffPending, ccHandoffFading;
    private long ccHandoffFadeStartMs;
    private int horizonMode = HORIZON_NONE;
    private float horizonNcFraction = 1f;
    private boolean systemBgSuppressed, systemBgActive, replayingSystemBg;
    private int page, barState;
    private float progress;
    private float panelSlideAlpha = 1f;
    private Object notificationLaunch;
    private float launchAlpha = 1f;
    private final Runnable wallpaperRefresh = () -> {
        if (portrait && NcBackgroundImage.WALLPAPER.equals(source.mode())) load(true);
    };
    private final Runnable ccHandoffFadeStep = new Runnable() {
        @Override public void run() {
            if (!ccHandoffPending || !ccHandoffFading) return;
            BackgroundLayer image = layer.get();
            if (image == null || !portrait || page != CONTROL_CENTER || syncControlCenter) {
                finishCcHandoff();
                return;
            }
            long elapsed = SystemClock.uptimeMillis() - ccHandoffFadeStartMs;
            if (elapsed >= CC_HANDOFF_FADE_MS) {
                finishCcHandoff();
                return;
            }
            float t = elapsed / (float) CC_HANDOFF_FADE_MS;
            float smooth = t * t * (3f - 2f * t);
            image.setAlpha(Math.max(0f, 1f - smooth));
            image.postOnAnimation(this);
        }
    };
    private final Runnable ccHandoffBeginFade = this::beginCcHandoffFade;
    private final Runnable ccHandoffNotifyNativeReady = () -> main.post(ccHandoffBeginFade);
    private final Runnable ccHandoffTimeout = () -> {
        if (!ccHandoffPending) return;
        BackgroundLayer image = layer.get();
        if (image != null) image.clearBackdrop();
        beginCcHandoffFade();
    };
    private final ViewTreeObserver.OnPreDrawListener switchPreDraw = () -> {
        if (isCrossPanelHorizontalSwitching() && !syncControlCenter && progress > 0f) {
            updateHorizonFractionFromViews();
            show();
        }
        return true;
    };

    NcBackground(XposedModule module) {
        this.module = module;
    }

    void install(ClassLoader cl) throws ReflectiveOperationException {
        Class<?> holder = cl.loadClass(PHONE + "VivoPanelViewHolder");
        Class<?> panel = cl.loadClass(SHADE + "NotificationPanelView");
        Class<?> controller = cl.loadClass(PHONE + "VivoPanelViewHolderController");
        Class<?> state = cl.loadClass(PHONE + "VivoPanelHolderState");
        Method attach = holder.getDeclaredMethod("onAttachedToWindow");
        Method detach = holder.getDeclaredMethod("onDetachedFromWindow");
        Method configuration = panel.getDeclaredMethod("dispatchConfigurationChanged", Configuration.class);
        Method radius = controller.getDeclaredMethod("applyBgRadius", float.class, int.class);
        Method holderBackground = holder.getDeclaredMethod("updateHolderBg", float.class, int.class);
        Method pageChanged = state.getDeclaredMethod("setCurHolderPage", int.class);
        Method panelState = state.getDeclaredMethod("getInstance");
        Field currentPage = state.getDeclaredField("mCurHolderPage");
        Field nc = controller.getDeclaredField("mNotificationPanelViewController");
        Field bar = cl.loadClass(SHADE + "NotificationPanelViewController").getDeclaredField("mBarState");
        currentPage.setAccessible(true);
        nc.setAccessible(true);
        bar.setAccessible(true);
        barField = bar;

        module.hook(attach).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            FrameLayout root = (FrameLayout) chain.getThisObject();
            for (int i = 0; i < root.getChildCount(); i++) {
                if (panel.isInstance(root.getChildAt(i))) {
                    attach(root, (FrameLayout) root.getChildAt(i));
                    break;
                }
            }
            return result;
        });
        module.hook(detach).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            if (chain.getThisObject() == panelHolder.get()) {
                portrait = false;
                resetHorizontalSwitchState();
                verticalSwitching = false;
                panelSlideAlpha = 1f;
                clearSwitchWatcher();
                discardBackground(false);
                systemBgSuppressed = false;
                systemBgActive = false;
                panelHolder.clear();
                shade.clear();
                qsCenterViewRef.clear();
                holderControllerRef.clear();
            }
            return chain.proceed();
        });
        module.hook(configuration).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            if (chain.getThisObject() == shade.get()) {
                boolean next = ((Configuration) chain.getArg(0)).orientation == Configuration.ORIENTATION_PORTRAIT;
                if (portrait != next) {
                    portrait = next;
                    if (next) {
                        main.post(() -> refreshSelection(true));
                    } else {
                        resetHorizontalSwitchState();
                        verticalSwitching = false;
                        panelSlideAlpha = 1f;
                        clearSwitchWatcher();
                        discardBackground(true);
                        syncSystemBg();
                    }
                }
            }
            return chain.proceed();
        });
        module.hook(radius).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object ctrl = chain.getThisObject();
            if (holderControllerRef.get() != ctrl) holderControllerRef = new WeakReference<>(ctrl);
            Object npvc = nc.get(ctrl);
            if (npvc != null) {
                if (npvcRef.get() != npvc) npvcRef = new WeakReference<>(npvc);
                updateBarState(bar.getInt(npvc));
            }
            return chain.proceed();
        });
        module.hook(holderBackground).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            float previous = progress;
            progress = clamp01((Float) chain.getArg(0));
            refreshBarState();
            if (progress == 0f) {
                notificationLaunch = null;
                launchAlpha = 1f;
                resetHorizontalSwitchState();
                verticalSwitching = false;
                panelSlideAlpha = 1f;
                updateSwitchWatcher();
            } else if (previous == 0f) {
                Object stateInstance = panelState.invoke(null);
                if (stateInstance != null) page = currentPage.getInt(stateInstance);
                refreshSelection(false);
            }
            // 在系统更新 mHolderBg 前已更新状态，让首帧就能精准抑制/放行原生模糊与暗灰蒙层。
            Object result = chain.proceed();
            if (portrait || progress == 0f) {
                show();
            }
            return result;
        });
        module.hook(pageChanged).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            page = (Integer) chain.getArg(0);
            if (page != CONTROL_CENTER) {
                cancelCcHandoff();
                if (!horizonSwitching && !verticalSwitching) {
                    panelSlideAlpha = 1f;
                }
            }
            if (portrait) show();
            syncSystemBg();
            return result;
        });

        installSwitchHooks(controller, state, panel);
        installSystemBgSuppression(cl, holder);

        Conf.subscribe(key -> {
            if (key == null || !key.startsWith("nc_background_")) return;
            main.post(() -> refreshSelection(true));
        });
        try {
            Method viewRoot = View.class.getMethod("getViewRootImpl");
            try {
                darkGlass = new PanelDarkGlass(module, viewRoot, panel);
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "panel dark glass unavailable", e);
            }
            getViewRoot = viewRoot;
        } catch (ReflectiveOperationException e) {
            Log.w(TAG, "nc background view root unavailable", e);
        }
        if (getViewRoot != null) {
            try {
                glassBackdrop = new NcGlassBackdrop(module, getViewRoot.getReturnType());
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "nc glass backdrop unavailable", e);
            }
        }
        installNotificationLaunch(cl);
        installWallpaperRefresh(cl);
    }

    private void installSwitchHooks(Class<?> controller, Class<?> state, Class<?> panel) {
        try {
            qsCenterViewField = controller.getDeclaredField("mQSCenterView");
            notiSlideStateField = controller.getDeclaredField("mNotiSlideState");
            superQsSlideStateField = controller.getDeclaredField("mSuperQSSlideState");
            qsCenterViewField.setAccessible(true);
            notiSlideStateField.setAccessible(true);
            superQsSlideStateField.setAccessible(true);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "nc panel switch fields unavailable", e);
        }
        try {
            Method slideBegin = controller.getDeclaredMethod("onPanelSlideBegin", boolean.class, boolean.class);
            module.hook(slideBegin).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object ctrl = chain.getThisObject();
                if (holderControllerRef.get() != ctrl) holderControllerRef = new WeakReference<>(ctrl);
                boolean fromPanel = (Boolean) chain.getArg(0);
                boolean toPanel = (Boolean) chain.getArg(1);
                horizonEnding = false;
                if (!fromPanel && toPanel) {
                    horizonMode = HORIZON_TO_NC;
                    horizonNcFraction = 0f;
                } else if (fromPanel && !toPanel) {
                    horizonMode = HORIZON_TO_CC;
                    horizonNcFraction = 1f;
                } else if (fromPanel) {
                    horizonMode = HORIZON_STAY_NC;
                    horizonNcFraction = 1f;
                } else {
                    horizonMode = HORIZON_STAY_CC;
                    horizonNcFraction = 0f;
                }
                if (!syncControlCenter) {
                    cancelCcHandoff();
                    if (horizonMode == HORIZON_TO_NC || horizonMode == HORIZON_TO_CC) {
                        if (glassBackdrop != null) glassBackdrop.resetTransition();
                        if (isCustomEligible() && progress > 0f) {
                            BackgroundLayer image = ensureLayer();
                            if (image != null) image.prepareTransitionBase();
                        }
                    }
                }
                Object result = chain.proceed();
                refreshQsCenterView(ctrl);
                updateSwitchWatcher();
                if (portrait) show();
                syncSystemBg();
                return result;
            });
            Method sliding = controller.getDeclaredMethod("onPanelSliding", boolean.class, float.class, boolean.class);
            module.hook(sliding).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                if (!syncControlCenter && isCrossPanelHorizontalSwitching()) {
                    boolean fromPanel = (Boolean) chain.getArg(0);
                    float slideProgress = (Float) chain.getArg(1);
                    boolean toStart = (Boolean) chain.getArg(2);
                    if (!toStart) {
                        if (horizonMode == HORIZON_TO_NC && !fromPanel) {
                            horizonNcFraction = clamp01(slideProgress);
                        } else if (horizonMode == HORIZON_TO_CC && fromPanel) {
                            horizonNcFraction = clamp01(1f - slideProgress);
                        }
                    }
                    if (portrait && progress > 0f) show();
                }
                return result;
            });
            Method slideEnd = controller.getDeclaredMethod("onPanelSlideEnd", float.class, boolean.class, boolean.class);
            module.hook(slideEnd).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                horizonEnding = true;
                horizonEndToNc = (Boolean) chain.getArg(1);
                Object result = chain.proceed();
                if (!syncControlCenter && isCrossPanelHorizontalSwitching() && portrait && progress > 0f) {
                    updateHorizonFractionFromViews();
                    show();
                }
                return result;
            });
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "nc panel slide hooks unavailable", e);
        }
        try {
            Method horizon = state.getDeclaredMethod("setHorizonSlideSwitching", boolean.class);
            module.hook(horizon).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                boolean next = (Boolean) chain.getArg(0);
                if (horizonSwitching != next) {
                    boolean wasCrossPanel = isCrossPanelHorizontalSwitching();
                    horizonSwitching = next;
                    if (!next) {
                        horizonMode = HORIZON_NONE;
                        horizonEnding = false;
                        if (!verticalSwitching) panelSlideAlpha = 1f;
                        if (!syncControlCenter && wasCrossPanel && page == CONTROL_CENTER
                                && isCustomEligible() && progress > 0f && hasTransitionBase()) {
                            // 回到控制中心时先在 ccThumb 完整遮罩下唤醒原生模糊，待 2 帧就绪后再隐藏底图，避免黑闪/桌面闪漏。
                            startCcHandoff();
                        } else {
                            cancelCcHandoff();
                            if (glassBackdrop != null) glassBackdrop.resetTransition();
                        }
                    }
                    updateSwitchWatcher();
                    if (ccHandoffPending) {
                        // 先唤醒原生 VivoDynamicBlurBg（此时 NcGlassBackdrop 仍兜底 ccThumb，零磁贴断档），
                        // 再进入原生首帧就绪等待态，待真实 NPU HardwareBuffer 提交后无感淡出底图。
                        syncSystemBg();
                        if (portrait) show();
                    } else {
                        // 先把自定义底图落位到最终不透明度，再按新状态抑制或恢复原生背景，避免首尾帧闪灰。
                        if (portrait) show();
                        syncSystemBg();
                    }
                }
                return result;
            });
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "nc horizon switch hook unavailable", e);
        }
        try {
            Method vertical = state.getDeclaredMethod("setVerticalSlideSwitching", boolean.class);
            module.hook(vertical).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                boolean next = (Boolean) chain.getArg(0);
                if (verticalSwitching != next) {
                    verticalSwitching = next;
                    if (!next && !horizonSwitching) panelSlideAlpha = 1f;
                    if (portrait) show();
                    syncSystemBg();
                }
                return result;
            });
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "nc vertical switch hook unavailable", e);
        }
        try {
            Method slidingAlpha = panel.getDeclaredMethod("setSlidingAlpha", float.class);
            module.hook(slidingAlpha).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                if (chain.getThisObject() == shade.get()) {
                    panelSlideAlpha = clamp01((Float) chain.getArg(0));
                    if (portrait && progress > 0f && !syncControlCenter && !horizonSwitching) show();
                }
                return result;
            });
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "nc panel sliding alpha hook unavailable", e);
        }
    }

    private void installSystemBgSuppression(ClassLoader cl, Class<?> holder) {
        try {
            Class<?> baseBg = cl.loadClass(BG_PKG + "VivoBackground");
            holderBgField = holder.getDeclaredField("mHolderBg");
            holderBgField.setAccessible(true);
            bgContainerField = baseBg.getDeclaredField("mContainer");
            bgContainerField.setAccessible(true);
            bgUpdateAlphaMethod = baseBg.getDeclaredMethod("updateBgViewAlpha", float.class);
            bgUpdateAlphaMethod.setAccessible(true);

            String[] impls = {"VivoDynamicBlurBg", "VivoStaticBlurBg", "VivoDefaultPanelBg"};
            for (String name : impls) {
                try {
                    Class<?> impl = cl.loadClass(BG_PKG + name);
                    if ("VivoDynamicBlurBg".equals(name)) {
                        try {
                            Method maxRad = impl.getDeclaredMethod("getMaxBlurRadius");
                            maxRad.setAccessible(true);
                            bgMaxBlurRadiusMethod = maxRad;
                        } catch (ReflectiveOperationException ignored) {
                        }
                    }
                    Method update = impl.getDeclaredMethod("updateBgViewAlpha", float.class);
                    module.hook(update).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                        if (replayingSystemBg) return chain.proceed();
                        FrameLayout root = panelHolder.get();
                        if (root == null || bgContainerField.get(chain.getThisObject()) != root) {
                            return chain.proceed();
                        }
                        if (shouldSuppressSystemBg()) {
                            boolean wasActive = systemBgActive;
                            systemBgSuppressed = true;
                            systemBgActive = false;
                            if (wasActive) {
                                // 首次切换为自定义底图时，向原生背景发送一次 0f 清理其模糊与暗灰染色材质。
                                return chain.proceed(new Object[]{0f});
                            }
                            return null;
                        }
                        float alpha = (Float) chain.getArg(0);
                        systemBgSuppressed = false;
                        systemBgActive = alpha > 0f;
                        return chain.proceed();
                    });
                } catch (ReflectiveOperationException e) {
                    Log.w(TAG, "nc background suppress hook skipped: " + name, e);
                }
            }
            try {
                Method curBlurRadius = holder.getDeclaredMethod("getCurBlurRadius");
                module.hook(curBlurRadius).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    if (chain.getThisObject() == panelHolder.get() && systemBgSuppressed) {
                        return progress;
                    }
                    return chain.proceed();
                });
            } catch (ReflectiveOperationException e) {
                Log.w(TAG, "nc background getCurBlurRadius hook unavailable", e);
            }
            initTargetCcBlurReflection(cl);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "nc system background suppression unavailable", e);
        }
    }

    private void initTargetCcBlurReflection(ClassLoader cl) {
        try {
            Method getGeo = View.class.getMethod("getBlurGeometry", int.class);
            Class<?> geoClass = getGeo.getReturnType();
            blurGeoRadiusField = geoClass.getField("mBlurRadius");
            blurGeoStyleField = geoClass.getField("mStyle");
            blurGeoUseNpuField = geoClass.getField("mUseNpu");
            try {
                blurGeoDarkenField = geoClass.getField("mDarkenPercent");
            } catch (NoSuchFieldException ignored) {
                blurGeoDarkenField = null;
            }
            viewGetBlurGeometryMethod = getGeo;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        try {
            Class<?> vivoView = Class.forName("android.view.VivoViewImpl");
            Method supportNpu = vivoView.getDeclaredMethod("getSupportNpuBlur");
            supportNpu.setAccessible(true);
            Field gain = vivoView.getDeclaredField("NPU_BLUR_RADIUS_GAIN");
            gain.setAccessible(true);
            getSupportNpuBlurMethod = supportNpu;
            npuBlurRadiusGainField = gain;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        try {
            Class<?> facade = cl.loadClass("com.vivo.common.utils.SystemPropertiesFacade");
            Method perf = facade.getDeclaredMethod("getPerformanceLevel");
            perf.setAccessible(true);
            getPerformanceLevelMethod = perf;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    /** 读取最终落定控制中心时 VivoDynamicBlurBg 在 VivoPanelViewHolder 上生效的实际模糊半径。 */
    private float resolveTargetCcBlurRadius() {
        FrameLayout holder = panelHolder.get();
        if (holder != null && viewGetBlurGeometryMethod != null
                && blurGeoRadiusField != null && blurGeoStyleField != null) {
            try {
                Object geo = viewGetBlurGeometryMethod.invoke(holder, 0);
                if (geo != null && blurGeoStyleField.getInt(geo) < 0) {
                    if (blurGeoUseNpuField != null) {
                        lastObservedUseNpu = blurGeoUseNpuField.getBoolean(geo);
                        npuObserved = true;
                    }
                    if (!systemBgSuppressed && systemBgActive && progress >= 0.99f) {
                        float live = blurGeoRadiusField.getFloat(geo);
                        if (Float.isFinite(live) && live > 0f) {
                            return Math.min(1f, live);
                        }
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        float rawMax = resolveRawMaxBlurRadius();
        float scaled = SystemGlass.scaleBgBlurRadius(rawMax);
        float gain = resolveNpuBlurRadiusGain();
        float effective = scaled * gain;
        return Float.isFinite(effective) ? Math.max(0f, Math.min(1f, effective)) : 0.16f;
    }

    private float resolveRawMaxBlurRadius() {
        FrameLayout holder = panelHolder.get();
        if (holder != null && holderBgField != null && bgMaxBlurRadiusMethod != null) {
            try {
                Object holderBg = holderBgField.get(holder);
                if (holderBg != null && bgMaxBlurRadiusMethod.getDeclaringClass().isInstance(holderBg)) {
                    Object res = bgMaxBlurRadiusMethod.invoke(holderBg);
                    if (res instanceof Float f && Float.isFinite(f) && f > 0f) {
                        return f;
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        return 0.20f;
    }

    /** 读取控制中心目标压暗比例：原生 CC 活跃态直读 mDarkenPercent，抑制态按 VivoDynamicBlurBg 档位映射。 */
    private float resolveTargetCcDarkenPercent() {
        FrameLayout holder = panelHolder.get();
        if (holder != null && viewGetBlurGeometryMethod != null && blurGeoDarkenField != null
                && !systemBgSuppressed && systemBgActive && progress >= 0.99f) {
            try {
                Object geo = viewGetBlurGeometryMethod.invoke(holder, 0);
                if (geo != null && (blurGeoStyleField == null || blurGeoStyleField.getInt(geo) < 0)) {
                    float live = blurGeoDarkenField.getFloat(geo);
                    if (Float.isFinite(live) && live >= 0f && live <= 1f) {
                        return live;
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        float rawMax = resolveRawMaxBlurRadius();
        if (rawMax <= 0.25f) return 0.56f;
        if (rawMax <= 0.50f) return 0.32f;
        return 0.14f;
    }

    private boolean expectsBlurredBackground() {
        if (getPerformanceLevelMethod == null) return false;
        try {
            Object level = getPerformanceLevelMethod.invoke(null);
            return level instanceof Integer perf && perf < 30;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    private float resolveNpuBlurRadiusGain() {
        if (getSupportNpuBlurMethod == null || npuBlurRadiusGainField == null) return 1f;
        try {
            Object support = getSupportNpuBlurMethod.invoke(null);
            if (!(support instanceof Integer s) || s <= 0) return 1f;
            boolean useNpu;
            if (npuObserved) {
                useNpu = lastObservedUseNpu;
            } else if (getPerformanceLevelMethod != null) {
                Object level = getPerformanceLevelMethod.invoke(null);
                useNpu = level instanceof Integer perf && perf < 30;
            } else {
                useNpu = true;
            }
            if (!useNpu) return 1f;
            float g = npuBlurRadiusGainField.getFloat(null);
            return Float.isFinite(g) && g > 0f ? g : 1f;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return 1f;
        }
    }

    private void installNotificationLaunch(ClassLoader cl) {
        try {
            Class<?> controller = cl.loadClass(
                    "com.android.systemui.statusbar.notification.NotificationTransitionAnimatorController");
            Class<?> state = cl.loadClass("com.android.systemui.animation.TransitionAnimator$State");
            Method start = controller.getDeclaredMethod("onIntentStarted", boolean.class);
            Method frame = controller.getDeclaredMethod("onTransitionAnimationProgress", state, float.class, float.class);
            Method end = controller.getDeclaredMethod("onTransitionAnimationEnd", boolean.class);
            Method cancel = controller.getDeclaredMethod("onTransitionAnimationCancelled");
            module.hook(start).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (isCustomEligible() && progress > 0f && (syncControlCenter || page != CONTROL_CENTER)) {
                    notificationLaunch = chain.getThisObject();
                }
                return chain.proceed();
            });
            module.hook(frame).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (notificationLaunch == chain.getThisObject()) {
                    // 与系统缩放通知面板使用同一个插值进度，弹簧回摆时也不会重新露出底图。
                    launchAlpha = Math.min(launchAlpha, Math.max(0f, 1f - (float) chain.getArg(1)));
                    show();
                }
                return chain.proceed();
            });
            module.hook(end).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (notificationLaunch == chain.getThisObject()) {
                    notificationLaunch = null;
                    // 系统随后才瞬间收起全屏面板。归零前的最后几帧也要保持隐藏。
                    launchAlpha = 0f;
                    show();
                }
                return chain.proceed();
            });
            module.hook(cancel).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (notificationLaunch == chain.getThisObject()) {
                    notificationLaunch = null;
                    launchAlpha = 1f;
                    show();
                }
                return chain.proceed();
            });
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "nc notification launch transition unavailable", e);
        }
    }

    private void installWallpaperRefresh(ClassLoader cl) {
        try {
            Method activityType = Class.forName("android.app.TaskInfo").getMethod("getActivityType");
            Class<?> tasks = cl.loadClass("com.android.systemui.shared.system.TaskStackChangeListeners$Impl");
            Method moved = tasks.getDeclaredMethod("onTaskMovedToFront", ActivityManager.RunningTaskInfo.class);
            module.hook(moved).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                Object task = chain.getArg(0);
                if (portrait && NcBackgroundImage.WALLPAPER.equals(source.mode()) && task != null
                        && (int) activityType.invoke(task) == HOME_TASK) {
                    main.removeCallbacks(wallpaperRefresh);
                    main.postDelayed(wallpaperRefresh, 350);
                }
                return result;
            });
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "nc wallpaper refresh unavailable", e);
        }
    }

    private void attach(FrameLayout holder, FrameLayout panel) {
        if (panelHolder.get() == holder && shade.get() == panel) return;
        portrait = panel.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
        clearSwitchWatcher();
        discardBackground(false);
        panelHolder = new WeakReference<>(holder);
        shade = new WeakReference<>(panel);
        if (darkGlass != null) darkGlass.attach(holder);
        if (!listening) {
            Context context = panel.getContext().getApplicationContext();
            // 使用字面量避免 API 34+ ACTION_WALLPAPER_CHANGED 弃用告警，行为完全一致。
            IntentFilter filter = new IntentFilter("android.intent.action.WALLPAPER_CHANGED");
            filter.addAction(Intent.ACTION_USER_PRESENT);
            context.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (portrait && NcBackgroundImage.WALLPAPER.equals(source.mode())) load(true);
                }
            }, filter, Context.RECEIVER_EXPORTED);
            listening = true;
        }
        refreshSelection(true);
    }

    private void refreshSelection(boolean applyNow) {
        if (!portrait) return;
        boolean sync = "1".equals(Conf.get(NcBackgroundImage.SYNC_CONTROL_CENTER, "0"));
        boolean syncChanged = sync != syncControlCenter;
        if (syncChanged) {
            syncControlCenter = sync;
            cancelCcHandoff();
            updateSwitchWatcher();
        }
        Source next = Source.read();
        if (!next.equals(source)) {
            source = next;
            if (NcBackgroundImage.SYSTEM.equals(next.mode())) {
                cancelCcHandoff();
                discardBackground(false);
            } else {
                load(true);
            }
        } else if (drawable == null && isCustomMode()) {
            load(false);
        }
        if (applyNow || syncChanged) {
            syncSystemBg();
            show();
        }
    }

    private void discardBackground(boolean deferRemoval) {
        request++;
        drawable = null;
        loading = false;
        if (!portrait) {
            notificationLaunch = null;
            launchAlpha = 1f;
        }
        removeLayer(deferRemoval);
        if (glassBackdrop != null && (!portrait || NcBackgroundImage.SYSTEM.equals(source.mode()))) {
            glassBackdrop.stop();
        }
    }

    private void load(boolean force) {
        FrameLayout panel = shade.get();
        Source current = source;
        if (!portrait || panel == null || !isCustomMode()) return;
        if (loading && !force) return;
        loading = true;
        int generation = ++request;
        Context context = panel.getContext();
        NcBackgroundImage.IO.execute(() -> {
            if (generation != request) return;
            Drawable result = null;
            try {
                result = current.image() == null ? NcBackgroundImage.readWallpaper(context)
                        : new BitmapDrawable(context.getResources(), NcBackgroundImage.decode(
                                ImageDecoder.createSource(() -> NcBackgroundImage.asset(module.openRemoteFile(current.image())))));
            } catch (ReflectiveOperationException | java.io.IOException | RuntimeException e) {
                Log.w(TAG, "nc background load failed", e);
            }
            Drawable loaded = result;
            main.post(() -> {
                if (generation != request) return;
                loading = false;
                if (loaded != null) {
                    drawable = loaded;
                    BackgroundLayer image = ensureLayer();
                    if (image != null) image.setImageDrawable(loaded);
                    syncSystemBg();
                    show();
                }
            });
        });
    }

    private boolean isCustomMode() {
        return !NcBackgroundImage.SYSTEM.equals(source.mode());
    }

    private boolean isCustomEligible() {
        return portrait && isCustomMode() && drawable != null && barState == SHADE_STATE;
    }

    private boolean isCrossPanelHorizontalSwitching() {
        return horizonSwitching && (horizonMode == HORIZON_TO_NC || horizonMode == HORIZON_TO_CC);
    }

    private boolean isSwitchingToControlCenter() {
        return !syncControlCenter && (isCrossPanelHorizontalSwitching() || verticalSwitching);
    }

    private boolean hasTransitionBase() {
        return glassBackdrop != null && glassBackdrop.hasTransitionBase();
    }

    private void startCcHandoff() {
        ccHandoffPending = true;
        ccHandoffFading = false;
        main.removeCallbacks(ccHandoffBeginFade);
        main.removeCallbacks(ccHandoffTimeout);
        BackgroundLayer image = layer.get();
        if (image != null) image.removeCallbacks(ccHandoffFadeStep);
        main.postDelayed(ccHandoffTimeout, CC_HANDOFF_TIMEOUT_MS);
    }

    private void beginCcHandoffFade() {
        if (!ccHandoffPending || ccHandoffFading) return;
        main.removeCallbacks(ccHandoffTimeout);
        BackgroundLayer image = layer.get();
        if (image == null || !portrait || page != CONTROL_CENTER || syncControlCenter) {
            finishCcHandoff();
            return;
        }
        image.onNativeHandoffCommitted();
        ccHandoffFading = true;
        ccHandoffFadeStartMs = SystemClock.uptimeMillis();
        image.postOnAnimation(ccHandoffFadeStep);
    }

    private void finishCcHandoff() {
        ccHandoffPending = false;
        ccHandoffFading = false;
        main.removeCallbacks(ccHandoffBeginFade);
        main.removeCallbacks(ccHandoffTimeout);
        BackgroundLayer image = layer.get();
        if (image != null) {
            image.removeCallbacks(ccHandoffFadeStep);
            image.clearBackdrop();
        }
        if (glassBackdrop != null) glassBackdrop.resetTransition();
        if (portrait) show();
    }

    private void cancelCcHandoff() {
        if (!ccHandoffPending && !ccHandoffFading) return;
        ccHandoffPending = false;
        ccHandoffFading = false;
        main.removeCallbacks(ccHandoffBeginFade);
        main.removeCallbacks(ccHandoffTimeout);
        BackgroundLayer image = layer.get();
        if (image != null) {
            image.removeCallbacks(ccHandoffFadeStep);
            image.clearHandoffArmed();
        }
        if (glassBackdrop != null) glassBackdrop.cancelNativeHandoff();
    }

    private void resetHorizontalSwitchState() {
        cancelCcHandoff();
        horizonSwitching = false;
        horizonMode = HORIZON_NONE;
        horizonEnding = false;
        horizonEndToNc = false;
        if (glassBackdrop != null) glassBackdrop.resetTransition();
    }

    private void refreshQsCenterView(Object ctrl) {
        if (ctrl == null || qsCenterViewField == null) return;
        try {
            Object qs = qsCenterViewField.get(ctrl);
            if (qs instanceof View view && qsCenterViewRef.get() != view) {
                qsCenterViewRef = new WeakReference<>(view);
            }
        } catch (IllegalAccessException ignored) {
        }
    }

    private View resolveQsCenterView() {
        View qs = qsCenterViewRef.get();
        if (qs != null) return qs;
        Object ctrl = holderControllerRef.get();
        if (ctrl != null) {
            refreshQsCenterView(ctrl);
            qs = qsCenterViewRef.get();
            if (qs != null) return qs;
        }
        FrameLayout holder = panelHolder.get();
        if (holder != null) {
            for (int i = 0; i < holder.getChildCount(); i++) {
                View child = holder.getChildAt(i);
                if (isControlCenter(child)) {
                    qsCenterViewRef = new WeakReference<>(child);
                    return child;
                }
            }
        }
        return null;
    }

    private int readSlideState(Field field) {
        Object ctrl = holderControllerRef.get();
        if (ctrl == null || field == null) return 0;
        try {
            return field.getInt(ctrl);
        } catch (IllegalAccessException ignored) {
            return 0;
        }
    }

    private void updateHorizonFractionFromViews() {
        if (horizonMode == HORIZON_TO_NC) {
            // 取消右滑回弹结束后系统会在 onPostSlideEnd 前瞬间重置 translationX=0，已落位时直接锁定目标态。
            if (horizonEnding && readSlideState(notiSlideStateField) == 1) {
                horizonNcFraction = horizonEndToNc ? 1f : 0f;
                return;
            }
            FrameLayout panel = shade.get();
            if (panel != null && panel.getWidth() > 0) {
                horizonNcFraction = clamp01(1f + panel.getTranslationX() / panel.getWidth());
            }
        } else if (horizonMode == HORIZON_TO_CC) {
            if (horizonEnding && readSlideState(superQsSlideStateField) == 1) {
                horizonNcFraction = horizonEndToNc ? 1f : 0f;
                return;
            }
            View qs = resolveQsCenterView();
            if (qs != null && qs.getWidth() > 0) {
                horizonNcFraction = clamp01(qs.getTranslationX() / qs.getWidth());
            }
        }
    }

    /**
     * 仅在已解锁竖屏、启用壁纸/自选背景且当前由自定义底图（含跨页过渡的不透明合成底图）独占画面时，
     * 抑制系统全屏模糊与暗灰/乳白融合蒙层，确保通知卡片、时钟与控制中心磁贴始终保持通透液态玻璃。
     * 切回 SYSTEM、进入锁屏/AOD、横屏、位于控制中心或控制中心交接期时，放行/恢复原生背景。
     */
    private boolean shouldSuppressSystemBg() {
        if (!isCustomEligible() || progress <= 0f) return false;
        if (syncControlCenter) return true;
        if (ccHandoffPending) return false;
        if (isCrossPanelHorizontalSwitching()) {
            return hasTransitionBase();
        }
        return page != CONTROL_CENTER && !verticalSwitching;
    }

    private void syncSystemBg() {
        boolean wantSuppress = shouldSuppressSystemBg();
        if (wantSuppress == systemBgSuppressed) return;
        FrameLayout holder = panelHolder.get();
        if (holder == null || holderBgField == null || bgUpdateAlphaMethod == null) {
            systemBgSuppressed = wantSuppress;
            return;
        }
        try {
            Object holderBg = holderBgField.get(holder);
            if (holderBg == null) {
                systemBgSuppressed = wantSuppress;
                return;
            }
            if (wantSuppress) {
                systemBgSuppressed = true;
                if (systemBgActive) {
                    systemBgActive = false;
                    invokeSystemBgAlpha(holderBg, 0f);
                }
            } else {
                systemBgSuppressed = false;
                if (progress > 0f) {
                    systemBgActive = true;
                    invokeSystemBgAlpha(holderBg, progress);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "nc system background sync failed", e);
            systemBgSuppressed = wantSuppress;
        }
    }

    private void invokeSystemBgAlpha(Object holderBg, float alpha) throws ReflectiveOperationException {
        replayingSystemBg = true;
        try {
            bgUpdateAlphaMethod.invoke(holderBg, alpha);
        } finally {
            replayingSystemBg = false;
        }
    }

    private void updateBarState(int next) {
        if (barState == next) return;
        barState = next;
        if (darkGlass != null) darkGlass.setUnlocked(barState == SHADE_STATE);
        syncSystemBg();
        if (portrait) show();
    }

    private void refreshBarState() {
        Object npvc = npvcRef.get();
        if (npvc == null || barField == null) return;
        try {
            int next = barField.getInt(npvc);
            if (barState != next) {
                barState = next;
                if (darkGlass != null) darkGlass.setUnlocked(barState == SHADE_STATE);
            }
        } catch (IllegalAccessException ignored) {
        }
    }

    private void updateSwitchWatcher() {
        boolean need = isCrossPanelHorizontalSwitching() && !syncControlCenter && isCustomMode() && progress > 0f;
        FrameLayout holder = panelHolder.get();
        View watched = watchedHolder.get();
        if (need && holder != null) {
            if (watched == holder) return;
            clearSwitchWatcher();
            ViewTreeObserver vto = holder.getViewTreeObserver();
            if (vto.isAlive()) {
                vto.addOnPreDrawListener(switchPreDraw);
                watchedHolder = new WeakReference<>(holder);
            }
        } else {
            clearSwitchWatcher();
        }
    }

    private void clearSwitchWatcher() {
        View watched = watchedHolder.get();
        watchedHolder.clear();
        if (watched != null) {
            ViewTreeObserver vto = watched.getViewTreeObserver();
            if (vto.isAlive()) vto.removeOnPreDrawListener(switchPreDraw);
        }
    }

    private BackgroundLayer ensureLayer() {
        BackgroundLayer image = layer.get();
        if (image != null) return image;
        FrameLayout holder = panelHolder.get();
        FrameLayout panel = shade.get();
        if (holder == null || panel == null) return null;
        image = new BackgroundLayer(holder.getContext());
        image.setVisibility(View.INVISIBLE);
        image.setAlpha(0f);
        image.setClickable(false);
        image.setFocusable(false);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        // 统一挂载到 VivoPanelViewHolder 下层，横/竖向切换控制中心时不会被通知面板缩放成小方块。
        holder.addView(image, sharedLayerIndex(holder, panel), new FrameLayout.LayoutParams(-1, -1));
        layer = new WeakReference<>(image);
        if (drawable != null) {
            image.setImageDrawable(drawable);
        }
        return image;
    }

    private void show() {
        BackgroundLayer image = layer.get();
        if (!isCustomEligible()) {
            if (image != null) image.setPresentation(0f, 1f, BACKDROP_NONE, 0f);
            return;
        }
        if (image == null) {
            image = ensureLayer();
            if (image == null) return;
        }
        boolean launching = notificationLaunch != null || launchAlpha < 1f;
        boolean switching = isSwitchingToControlCenter();
        // 首次通过系统命令展开通知时，厂商页码可能仍为初始值 0；只有 2 明确表示控制中心。
        boolean coverPage = syncControlCenter || page != CONTROL_CENTER;
        float alpha;
        float scale;
        int backdropMode;
        float backdropBlend;
        if (progress <= 0f) {
            alpha = 0f;
            scale = 1f;
            backdropMode = BACKDROP_NONE;
            backdropBlend = 0f;
        } else if (ccHandoffPending && !syncControlCenter && page == CONTROL_CENTER) {
            if (ccHandoffFading) return;
            Bitmap handoffBase = glassBackdrop != null ? glassBackdrop.getTransitionBase() : null;
            if (handoffBase != null) {
                image.setCcHandoff(handoffBase);
                return;
            }
            cancelCcHandoff();
            alpha = 0f;
            scale = 1f;
            backdropMode = BACKDROP_NONE;
            backdropBlend = 0f;
        } else if (switching) {
            float switchWeight = isCrossPanelHorizontalSwitching()
                    ? easeOpacity(horizonNcFraction)
                    : currentPanelAlpha();
            alpha = easeOpacity(progress) * switchWeight * launchAlpha;
            scale = 1f;
            backdropBlend = alpha;
            if (isCrossPanelHorizontalSwitching()) {
                if (hasTransitionBase()) {
                    backdropMode = BACKDROP_BLEND;
                } else {
                    backdropMode = (horizonMode == HORIZON_TO_CC && alpha >= 0.80f)
                            ? BACKDROP_FULL : BACKDROP_NONE;
                }
            } else {
                backdropMode = alpha >= 0.5f ? BACKDROP_FULL : BACKDROP_NONE;
            }
        } else if (coverPage) {
            alpha = easeOpacity(progress) * launchAlpha;
            scale = launching ? 1f : easeScale(progress);
            backdropMode = alpha > 0f ? BACKDROP_FULL : BACKDROP_NONE;
            backdropBlend = 1f;
        } else {
            alpha = 0f;
            scale = 1f;
            backdropMode = BACKDROP_NONE;
            backdropBlend = 0f;
        }
        image.setPresentation(alpha, scale, backdropMode, backdropBlend);
    }

    private float currentPanelAlpha() {
        FrameLayout panel = shade.get();
        if (panel == null || panel.getVisibility() != View.VISIBLE) return 0f;
        return clamp01(panel.getAlpha() * panelSlideAlpha);
    }

    /** 柔和无死区透明度曲线：起手柔和无突兀跳变、中段跟手、落位干脆。 */
    private static float easeOpacity(float t) {
        float c = clamp01(t);
        float smooth = c * c * (3f - 2f * c);
        return 0.35f * c + 0.65f * smooth;
    }

    /** 轻微纵深缩放（1.045 -> 1.000）：全程铺满无黑边，落位还原 1:1 清晰画质。 */
    private static float easeScale(float t) {
        float inv = 1f - clamp01(t);
        return 1f + DEPTH_SCALE_EXTRA * inv * inv;
    }

    private static float clamp01(float value) {
        if (Float.isNaN(value) || value <= 0f) return 0f;
        return Math.min(1f, value);
    }

    private int sharedLayerIndex(FrameLayout holder, View notificationPanel) {
        // 公共底图放在两页内容下面，横滑切页时不会遮挡内容，也不会随通知面板缩成方块。
        for (int i = 0; i < holder.getChildCount(); i++) {
            View child = holder.getChildAt(i);
            if (child == notificationPanel || isControlCenter(child)) return i;
        }
        return holder.getChildCount();
    }

    static boolean isControlCenter(View view) {
        return CONTROL_CENTER_WINDOW.equals(view.getClass().getName());
    }

    private void removeLayer(boolean deferRemoval) {
        BackgroundLayer image = layer.get();
        layer.clear();
        if (image == null) return;
        image.release();
        if (!(image.getParent() instanceof FrameLayout parent)) return;
        if (deferRemoval) {
            // 通知面板可能正被公共父容器遍历以分发配置。先隐藏，遍历结束再移除。
            image.setVisibility(View.GONE);
            main.post(() -> parent.removeView(image));
        } else {
            parent.removeView(image);
        }
    }

    private final class BackgroundLayer extends View {
        private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint overlayPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect drawDst = new Rect();
        private Drawable image;
        private Bitmap frame;
        private Bitmap transitionBase;
        private int transitionAlphaInt = -1;
        private int frameWidth, frameHeight;
        private boolean rasterizing;
        private volatile int frameRequest;
        private boolean backdropActive;
        private boolean handoffArmed;

        BackgroundLayer(Context context) {
            super(context);
        }

        @Override public boolean hasOverlappingRendering() {
            // 单层不透明位图绘制，禁止 HWUI 在渐变透明度期间分配离屏 FBO，保持满帧低功耗。
            return false;
        }

        void setImageDrawable(Drawable image) {
            this.image = image;
            frameRequest++;
            frameWidth = frameHeight = 0;
            frame = null;
            rasterizing = false;
            clearBackdrop();
            if (image == null) {
                invalidate();
                return;
            }
            int targetW = resolveTargetWidth();
            int targetH = resolveTargetHeight();
            prepareFrame(targetW, targetH);
            invalidate();
        }

        void release() {
            image = null;
            frameRequest++;
            frameWidth = frameHeight = 0;
            frame = null;
            transitionBase = null;
            transitionAlphaInt = -1;
            rasterizing = false;
            handoffArmed = false;
            clearBackdrop();
        }

        void onNativeHandoffCommitted() {
            handoffArmed = false;
            backdropActive = false;
        }

        void clearHandoffArmed() {
            handoffArmed = false;
        }

        void setCcHandoff(Bitmap base) {
            if (getVisibility() != View.VISIBLE) setVisibility(View.VISIBLE);
            boolean redraw = transitionBase != base || transitionAlphaInt != 0;
            transitionBase = base;
            transitionAlphaInt = 0;
            if (getAlpha() != 1f) setAlpha(1f);
            if (getScaleX() != 1f) setScaleX(1f);
            if (getScaleY() != 1f) setScaleY(1f);
            if (!handoffArmed) {
                boolean armed = false;
                if (glassBackdrop != null) {
                    Object root = resolveViewRoot();
                    if (root != null) {
                        try {
                            armed = glassBackdrop.beginNativeHandoff(this, root, base,
                                    expectsBlurredBackground(), ccHandoffNotifyNativeReady);
                        } catch (ReflectiveOperationException | RuntimeException e) {
                            Log.w(TAG, "nc cc native handoff failed", e);
                        }
                    }
                }
                if (armed) {
                    handoffArmed = true;
                    backdropActive = true;
                } else {
                    clearBackdrop();
                    main.post(ccHandoffBeginFade);
                }
            }
            if (redraw) invalidate();
        }

        void setPresentation(float alpha, float scale, int backdropMode, float backdropBlend) {
            handoffArmed = false;
            boolean visible = alpha > 0f || backdropMode == BACKDROP_BLEND;
            if (!visible) {
                hideLayer();
                return;
            }
            if (backdropMode == BACKDROP_BLEND) {
                boolean blended;
                if (backdropBlend >= 0.998f) {
                    ensureBackdrop();
                    blended = true;
                } else {
                    blended = ensureBlendedBackdrop(backdropBlend);
                }
                Bitmap base = blended && glassBackdrop != null ? glassBackdrop.getTransitionBase() : null;
                if (base != null) {
                    if (getVisibility() != View.VISIBLE) setVisibility(View.VISIBLE);
                    int alphaInt = Math.max(0, Math.min(255, Math.round(backdropBlend * 255f)));
                    boolean redraw = transitionBase != base || transitionAlphaInt != alphaInt;
                    transitionBase = base;
                    transitionAlphaInt = alphaInt;
                    if (getAlpha() != 1f) setAlpha(1f);
                    if (Float.compare(getScaleX(), scale) != 0) setScaleX(scale);
                    if (Float.compare(getScaleY(), scale) != 0) setScaleY(scale);
                    if (redraw) invalidate();
                    return;
                }
                if (alpha <= 0f) {
                    hideLayer();
                    return;
                }
                if (getVisibility() != View.VISIBLE) setVisibility(View.VISIBLE);
                // NC -> CC 起手首帧 LayerRecorder 尚未吐出画面前保持完整不透明底图，避免底层桌面闪漏。
                float fallbackAlpha = (horizonMode == HORIZON_TO_CC && backdropBlend >= 0.80f) ? 1f : alpha;
                clearTransitionOverlay();
                if (Float.compare(getAlpha(), fallbackAlpha) != 0) setAlpha(fallbackAlpha);
                if (Float.compare(getScaleX(), scale) != 0) setScaleX(scale);
                if (Float.compare(getScaleY(), scale) != 0) setScaleY(scale);
                return;
            }
            if (getVisibility() != View.VISIBLE) setVisibility(View.VISIBLE);
            clearTransitionOverlay();
            if (Float.compare(getAlpha(), alpha) != 0) setAlpha(alpha);
            if (Float.compare(getScaleX(), scale) != 0) setScaleX(scale);
            if (Float.compare(getScaleY(), scale) != 0) setScaleY(scale);
            if (backdropMode == BACKDROP_FULL) {
                ensureBackdrop();
            } else {
                clearBackdrop();
            }
        }

        private void hideLayer() {
            if (getVisibility() != View.INVISIBLE) setVisibility(View.INVISIBLE);
            clearTransitionOverlay();
            if (getAlpha() != 0f) setAlpha(0f);
            if (getScaleX() != 1f) setScaleX(1f);
            if (getScaleY() != 1f) setScaleY(1f);
            clearBackdrop();
        }

        private void clearTransitionOverlay() {
            if (transitionBase != null || transitionAlphaInt != -1) {
                transitionBase = null;
                transitionAlphaInt = -1;
                invalidate();
            }
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            setPivotX(width * 0.5f);
            setPivotY(height * 0.5f);
            prepareFrame(width, height);
        }

        @Override protected void onDraw(Canvas canvas) {
            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) return;
            Bitmap base = transitionBase;
            Bitmap cached = frame;
            if (base != null && !base.isRecycled()) {
                drawDst.set(0, 0, width, height);
                if (base.getWidth() == width && base.getHeight() == height) {
                    canvas.drawBitmap(base, 0f, 0f, bitmapPaint);
                } else {
                    canvas.drawBitmap(base, null, drawDst, bitmapPaint);
                }
                int alphaInt = transitionAlphaInt;
                if (alphaInt > 0) {
                    overlayPaint.setAlpha(alphaInt);
                    if (cached != null && !cached.isRecycled()) {
                        if (cached.getWidth() == width && cached.getHeight() == height) {
                            canvas.drawBitmap(cached, 0f, 0f, overlayPaint);
                        } else {
                            canvas.drawBitmap(cached, null, drawDst, overlayPaint);
                        }
                    } else if (image != null) {
                        NcBackgroundImage.drawBackground(canvas, image);
                    }
                }
                return;
            }
            if (cached != null && !cached.isRecycled()) {
                if (cached.getWidth() == width && cached.getHeight() == height) {
                    canvas.drawBitmap(cached, 0f, 0f, bitmapPaint);
                } else {
                    drawDst.set(0, 0, width, height);
                    canvas.drawBitmap(cached, null, drawDst, bitmapPaint);
                }
            } else if (image != null) {
                // 缓存帧异步光栅化完成前直接绘制原图，保证首帧零黑闪。
                NcBackgroundImage.drawBackground(canvas, image);
            }
        }

        private int resolveTargetWidth() {
            if (getWidth() > 0) return getWidth();
            FrameLayout holder = panelHolder.get();
            if (holder != null && holder.getWidth() > 0) return holder.getWidth();
            WindowManager wm = getContext().getSystemService(WindowManager.class);
            if (wm != null) return wm.getCurrentWindowMetrics().getBounds().width();
            return getResources().getDisplayMetrics().widthPixels;
        }

        private int resolveTargetHeight() {
            if (getHeight() > 0) return getHeight();
            FrameLayout holder = panelHolder.get();
            if (holder != null && holder.getHeight() > 0) return holder.getHeight();
            WindowManager wm = getContext().getSystemService(WindowManager.class);
            if (wm != null) return wm.getCurrentWindowMetrics().getBounds().height();
            return getResources().getDisplayMetrics().heightPixels;
        }

        private void prepareFrame(int width, int height) {
            if (image == null || width <= 0 || height <= 0) return;
            if (width == frameWidth && height == frameHeight && (frame != null || rasterizing)) return;
            frameWidth = width;
            frameHeight = height;
            frame = null;
            rasterizing = true;
            clearBackdrop();
            int generation = ++frameRequest;
            Drawable currentImage = image;
            Drawable.ConstantState state = currentImage.getConstantState();
            Context context = getContext();
            if (state == null) {
                rasterizing = false;
                frame = rasterize(context, currentImage, width, height);
                onFrameReady();
                return;
            }
            NcBackgroundImage.IO.execute(() -> {
                if (generation != frameRequest) return;
                Bitmap sample = rasterize(context, state.newDrawable(context.getResources()).mutate(), width, height);
                main.post(() -> {
                    if (generation != frameRequest) return;
                    rasterizing = false;
                    frame = sample;
                    onFrameReady();
                });
            });
        }

        private void onFrameReady() {
            if (frame == null) return;
            invalidate();
            if (portrait && progress > 0f) {
                show();
                FrameLayout holder = panelHolder.get();
                if (holder != null) holder.invalidate();
            }
        }

        private Bitmap rasterize(Context context, Drawable src, int width, int height) {
            try {
                return NcBackgroundImage.rasterize(context, src, width, height);
            } catch (RuntimeException e) {
                Log.w(TAG, "nc background rasterize failed", e);
                return null;
            }
        }

        void prepareTransitionBase() {
            if (glassBackdrop == null || frame == null || frame.isRecycled() || getViewRoot == null) return;
            Object root = resolveViewRoot();
            if (root != null) {
                glassBackdrop.captureTransitionBase(root, frame,
                        resolveTargetCcBlurRadius(), resolveTargetCcDarkenPercent());
            }
        }

        private Object resolveViewRoot() {
            if (getViewRoot == null) return null;
            try {
                return getViewRoot.invoke(this);
            } catch (ReflectiveOperationException e) {
                return null;
            }
        }

        void ensureBackdrop() {
            if (glassBackdrop == null || frame == null || frame.isRecycled()) return;
            Object root = resolveViewRoot();
            if (root == null) return;
            try {
                glassBackdrop.set(this, root, frame);
                backdropActive = true;
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "nc glass backdrop failed", e);
            }
        }

        boolean ensureBlendedBackdrop(float blendAlpha) {
            if (glassBackdrop == null || frame == null || frame.isRecycled()) return false;
            Object root = resolveViewRoot();
            if (root == null) return false;
            try {
                if (glassBackdrop.setBlended(this, root, frame, blendAlpha,
                        resolveTargetCcBlurRadius(), resolveTargetCcDarkenPercent())) {
                    backdropActive = true;
                    return true;
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "nc blended glass backdrop failed", e);
            }
            // 原生 LayerRecorder 尚未就绪或底层为受保护画面时，仅在 NC 占比占优时保持自定义底图，否则放行原生模糊。
            if (horizonMode == HORIZON_TO_CC && blendAlpha >= 0.80f) {
                ensureBackdrop();
            } else {
                clearBackdrop();
            }
            return false;
        }

        void clearBackdrop() {
            handoffArmed = false;
            if (!backdropActive) return;
            backdropActive = false;
            if (glassBackdrop != null) glassBackdrop.clear(this);
        }
    }
}
