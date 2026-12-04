package io.luze0y.islandglass;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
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
    private static final String SHADE = "com.android.systemui.shade.";
    private static final String CONTROL_CENTER_WINDOW =
            "com.vivo.systemuiplugin.systemui.vivoqscenter.QSCenterWindowView";
    private static final int CONTROL_CENTER = 2;
    private static final int SHADE_STATE = 0;
    private static final int HOME_TASK = 2;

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
    private volatile Source source = Source.read();
    private Drawable drawable;
    private Method getViewRoot, setRecordingTarget;
    private NcGlassBackdrop glassBackdrop;
    private PanelDarkGlass darkGlass;
    private volatile int request;
    private volatile boolean portrait;
    private boolean loading, listening, syncControlCenter;
    private int page, barState;
    private float progress;
    private Object notificationLaunch;
    private float launchAlpha = 1f;
    private final Runnable wallpaperRefresh = () -> {
        if (portrait && NcBackgroundImage.WALLPAPER.equals(source.mode())) load();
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
                discardBackground(false);
                panelHolder.clear();
                shade.clear();
            }
            return chain.proceed();
        });
        module.hook(configuration).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            if (chain.getThisObject() == shade.get()) {
                boolean next = ((Configuration) chain.getArg(0)).orientation == Configuration.ORIENTATION_PORTRAIT;
                if (portrait != next) {
                    portrait = next;
                    if (next) main.post(this::refreshSelection);
                    else discardBackground(true);
                }
            }
            return chain.proceed();
        });
        module.hook(radius).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object npvc = nc.get(chain.getThisObject());
            if (npvc != null) {
                barState = bar.getInt(npvc);
                if (darkGlass != null) darkGlass.setUnlocked(barState == SHADE_STATE);
            }
            return chain.proceed();
        });
        module.hook(holderBackground).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            float previous = progress;
            progress = Math.max(0f, Math.min(1f, (Float) chain.getArg(0)));
            if (progress == 0f) {
                notificationLaunch = null;
                launchAlpha = 1f;
            }
            if (previous == 0f && progress > 0f) {
                Object stateInstance = panelState.invoke(null);
                if (stateInstance != null) page = currentPage.getInt(stateInstance);
                refreshSelection();
            } else if (portrait) {
                show();
            }
            return result;
        });
        module.hook(pageChanged).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            page = (Integer) chain.getArg(0);
            if (portrait) show();
            return result;
        });
        Conf.subscribe(key -> {
            if (key == null || !key.startsWith("nc_background_")) return;
            main.post(this::refreshSelection);
        });
        try {
            Method viewRoot = View.class.getMethod("getViewRootImpl");
            try {
                darkGlass = new PanelDarkGlass(module, viewRoot, panel);
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "panel dark glass unavailable", e);
            }
            setRecordingTarget = viewRoot.getReturnType().getMethod("setLRTargetingSurfaceView", SurfaceView.class);
            getViewRoot = viewRoot;
        } catch (ReflectiveOperationException e) {
            Log.w(TAG, "nc background recording target unavailable", e);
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
                if (portrait && progress > 0f && barState == SHADE_STATE && !NcBackgroundImage.SYSTEM.equals(source.mode())) {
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
        discardBackground(false);
        panelHolder = new WeakReference<>(holder);
        shade = new WeakReference<>(panel);
        if (darkGlass != null) darkGlass.attach(holder);
        if (!listening) {
            Context context = panel.getContext().getApplicationContext();
            IntentFilter filter = new IntentFilter(Intent.ACTION_WALLPAPER_CHANGED);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            context.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (portrait && NcBackgroundImage.WALLPAPER.equals(source.mode())) reload();
                }
            }, filter, Context.RECEIVER_EXPORTED);
            listening = true;
        }
        refreshSelection();
    }

    private void refreshSelection() {
        if (!portrait) return;
        boolean sync = "1".equals(Conf.get(NcBackgroundImage.SYNC_CONTROL_CENTER, "0"));
        if (sync != syncControlCenter) {
            syncControlCenter = sync;
            removeLayer(false);
        }
        Source next = Source.read();
        if (!next.equals(source)) {
            source = next;
            reload();
        } else if (drawable == null) {
            load();
        }
        show();
    }

    private void reload() {
        discardBackground(false);
        load();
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

    private void load() {
        FrameLayout panel = shade.get();
        Source current = source;
        if (!portrait || panel == null || loading || NcBackgroundImage.SYSTEM.equals(current.mode())) return;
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
                    BackgroundLayer image = layer.get();
                    if (image != null) image.setImageDrawable(loaded);
                    show();
                }
            });
        });
    }

    private void show() {
        if (!portrait || drawable == null) return;
        BackgroundLayer image = layer.get();
        // 首次通过系统命令展开通知时，厂商页码可能仍为初始值 0；只有 2 明确表示控制中心。
        boolean coverPage = syncControlCenter || page != CONTROL_CENTER;
        if (image == null) {
            FrameLayout panel = shade.get();
            FrameLayout parent = syncControlCenter ? panelHolder.get() : panel;
            if (parent == null) return;
            image = new BackgroundLayer(parent.getContext());
            image.setVisibility(View.INVISIBLE);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            image.setImageDrawable(drawable);
            int index = syncControlCenter ? sharedLayerIndex(parent, panel) : 0;
            parent.addView(image, index, new FrameLayout.LayoutParams(-1, -1));
            layer = new WeakReference<>(image);
        }
        float alpha = coverPage && barState == SHADE_STATE ? progress * launchAlpha : 0f;
        image.setOpacity(alpha, notificationLaunch != null || launchAlpha == 0f);
    }

    private int sharedLayerIndex(FrameLayout holder, View notificationPanel) {
        // 公共底图放在两页内容下面，横滑切页时两边继续共用同一张图。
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
        if (image == null || !(image.getParent() instanceof FrameLayout parent)) return;
        image.surface.setImageDrawable(null);
        if (deferRemoval) {
            // 通知面板可能正被公共父容器遍历以分发配置。先停用 Surface，遍历结束再移除。
            image.setVisibility(View.GONE);
            main.post(() -> parent.removeView(image));
        } else {
            parent.removeView(image);
        }
    }

    private final class BackgroundLayer extends FrameLayout {
        private final BackgroundSurface surface;

        BackgroundLayer(Context context) {
            super(context);
            surface = new BackgroundSurface(context);
            addView(surface, new FrameLayout.LayoutParams(-1, -1));
        }

        void setImageDrawable(Drawable image) {
            surface.setImageDrawable(image);
            invalidate();
        }

        void setOpacity(float alpha, boolean launching) {
            // 窗口下方的 SurfaceView 只会改变窗口打孔的透明度，窗口本身透明时底图仍可能全亮。
            // 通知启动的半透明帧由普通 View 绘制；普通下拉和横滑继续用 Surface 给原生玻璃取样。
            boolean drawExit = launching && alpha < 1f;
            int surfaceVisibility = alpha > 0f && !drawExit ? View.VISIBLE : View.INVISIBLE;
            setWillNotDraw(!drawExit && alpha != 1f);
            if (surface.getVisibility() != surfaceVisibility) surface.setVisibility(surfaceVisibility);
            if (surfaceVisibility == View.VISIBLE) {
                surface.setAlpha(alpha);
                surface.ensureBackdrop();
            } else {
                surface.clearBackdrop();
            }
            setAlpha(drawExit ? alpha : 1f);
            setVisibility(alpha > 0f ? View.VISIBLE : View.INVISIBLE);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            // Surface 创建并首次出帧前也有同一张底图，交接时不会露出空白帧。
            if (surface.image != null) NcBackgroundImage.drawBackground(canvas, surface.image);
        }
    }

    private final class BackgroundSurface extends SurfaceView implements SurfaceHolder.Callback {
        private Drawable image;
        private Bitmap frame;
        private Object recordingRoot;
        private int frameWidth, frameHeight;
        private volatile int frameRequest;

        BackgroundSurface(Context context) {
            super(context);
            getHolder().addCallback(this);
        }

        void setImageDrawable(Drawable image) {
            this.image = image;
            frameRequest++;
            frameWidth = frameHeight = 0;
            frame = null;
            if (glassBackdrop != null) glassBackdrop.clear(this);
            if (image == null) {
                clearRecordingTarget();
                return;
            }
            prepareFrame(getWidth(), getHeight());
            drawImage(getHolder());
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            prepareFrame(width, height);
        }

        @Override public void surfaceCreated(SurfaceHolder holder) {}

        @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            prepareFrame(width, height);
            if (drawImage(holder) && recordingRoot == null && getViewRoot != null) {
                try {
                    Object root = getViewRoot.invoke(this);
                    if (root != null) {
                        // 卡片、按钮和文字沿用系统材质分组，共用这张底图作为取样源。
                        setRecordingTarget.invoke(root, this);
                        recordingRoot = root;
                        publishFrame();
                    }
                } catch (ReflectiveOperationException e) {
                    Log.w(TAG, "nc background recording target failed", e);
                }
            }
        }

        private void prepareFrame(int width, int height) {
            if (glassBackdrop == null || image == null || width <= 0 || height <= 0
                    || width == frameWidth && height == frameHeight) return;
            frameWidth = width;
            frameHeight = height;
            frame = null;
            glassBackdrop.clear(this);
            int generation = ++frameRequest;
            Drawable.ConstantState state = image.getConstantState();
            Context context = getContext();
            if (state == null) {
                frame = rasterize(context, image, width, height);
                publishFrame();
                return;
            }
            NcBackgroundImage.IO.execute(() -> {
                if (generation != frameRequest) return;
                Bitmap sample = rasterize(context, state.newDrawable(context.getResources()).mutate(), width, height);
                main.post(() -> {
                    if (generation != frameRequest) return;
                    frame = sample;
                    publishFrame();
                });
            });
        }

        private Bitmap rasterize(Context context, Drawable image, int width, int height) {
            try {
                return NcBackgroundImage.rasterize(context, image, width, height);
            } catch (RuntimeException e) {
                Log.w(TAG, "nc glass backdrop rasterize failed", e);
                return null;
            }
        }

        void ensureBackdrop() {
            if (glassBackdrop == null || frame == null || getViewRoot == null) return;
            Object root = recordingRoot;
            if (root == null) {
                try {
                    root = getViewRoot.invoke(this);
                } catch (ReflectiveOperationException e) {
                    return;
                }
            }
            if (root == null) return;
            try {
                glassBackdrop.set(this, root, frame);
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "nc glass backdrop failed", e);
            }
        }

        void clearBackdrop() {
            if (glassBackdrop != null) glassBackdrop.clear(this);
        }

        private void publishFrame() {
            if (glassBackdrop == null || frame == null) return;
            if (getVisibility() != View.VISIBLE && recordingRoot == null) return;
            Object root = recordingRoot;
            if (root == null && getViewRoot != null) {
                try {
                    root = getViewRoot.invoke(this);
                } catch (ReflectiveOperationException e) {
                    return;
                }
            }
            if (root == null) return;
            try {
                glassBackdrop.set(this, root, frame);
                invalidate();
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "nc glass backdrop failed", e);
            }
        }

        @Override public void surfaceDestroyed(SurfaceHolder holder) {
            if (glassBackdrop != null) glassBackdrop.clear(this);
            clearRecordingTarget();
        }

        private void clearRecordingTarget() {
            if (recordingRoot == null) return;
            try {
                setRecordingTarget.invoke(recordingRoot, (SurfaceView) null);
            } catch (ReflectiveOperationException e) {
                Log.w(TAG, "nc background recording target cleanup failed", e);
            } finally {
                recordingRoot = null;
            }
        }

        private boolean drawImage(SurfaceHolder holder) {
            if (image == null || !holder.getSurface().isValid()) return false;
            Canvas canvas;
            try {
                canvas = holder.lockHardwareCanvas();
            } catch (IllegalStateException e) {
                Log.w(TAG, "nc background surface unavailable", e);
                return false;
            }
            if (canvas == null) return false;
            try {
                NcBackgroundImage.drawBackground(canvas, image);
            } finally {
                holder.unlockCanvasAndPost(canvas);
            }
            return true;
        }
    }
}
