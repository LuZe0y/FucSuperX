package io.luze0y.islandglass;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
    private static final int NOTIFICATIONS = 1;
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
    private WeakReference<BackgroundSurface> layer = new WeakReference<>(null);
    private volatile Source source = Source.read();
    private Drawable drawable;
    private Method getViewRoot, setRecordingTarget;
    private NcGlassBackdrop glassBackdrop;
    private int request;
    private boolean loading, listening, syncControlCenter;
    private int page, barState;
    private float progress;

    NcBackground(XposedModule module) {
        this.module = module;
    }

    void install(ClassLoader cl) throws ReflectiveOperationException {
        Class<?> holder = cl.loadClass(PHONE + "VivoPanelViewHolder");
        Class<?> panel = cl.loadClass(SHADE + "NotificationPanelView");
        Class<?> controller = cl.loadClass(PHONE + "VivoPanelViewHolderController");
        Class<?> state = cl.loadClass(PHONE + "VivoPanelHolderState");
        Method attach = holder.getDeclaredMethod("onAttachedToWindow");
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
        module.hook(radius).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            if (drawable != null || !NcBackgroundImage.SYSTEM.equals(source.mode())) {
                barState = bar.getInt(nc.get(chain.getThisObject()));
            }
            return chain.proceed();
        });
        module.hook(holderBackground).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            float previous = progress;
            progress = Math.max(0f, Math.min(1f, (Float) chain.getArg(0)));
            if (previous == 0f && progress > 0f) {
                page = currentPage.getInt(panelState.invoke(null));
                refreshSelection();
            }
            show();
            return result;
        });
        module.hook(pageChanged).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            page = (Integer) chain.getArg(0);
            show();
            return result;
        });
        Conf.subscribe(key -> {
            if (key == null || !key.startsWith("nc_background_")) return;
            main.post(this::refreshSelection);
        });
        try {
            Method viewRoot = View.class.getMethod("getViewRootImpl");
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
        installWallpaperRefresh(cl);
    }

    private void installWallpaperRefresh(ClassLoader cl) {
        try {
            Method activityType = Class.forName("android.app.TaskInfo").getMethod("getActivityType");
            Class<?> tasks = cl.loadClass("com.android.systemui.shared.system.TaskStackChangeListeners$Impl");
            Method moved = tasks.getDeclaredMethod("onTaskMovedToFront", ActivityManager.RunningTaskInfo.class);
            module.hook(moved).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                Object task = chain.getArg(0);
                if (NcBackgroundImage.WALLPAPER.equals(source.mode()) && task != null
                        && (int) activityType.invoke(task) == HOME_TASK) {
                    main.postDelayed(() -> {
                        if (NcBackgroundImage.WALLPAPER.equals(source.mode())) load();
                    }, 350);
                }
                return result;
            });
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "nc wallpaper refresh unavailable", e);
        }
    }

    private void attach(FrameLayout holder, FrameLayout panel) {
        if (panelHolder.get() == holder && shade.get() == panel) return;
        removeLayer();
        panelHolder = new WeakReference<>(holder);
        shade = new WeakReference<>(panel);
        if (!listening) {
            Context context = panel.getContext().getApplicationContext();
            IntentFilter filter = new IntentFilter(Intent.ACTION_WALLPAPER_CHANGED);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            context.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (NcBackgroundImage.WALLPAPER.equals(source.mode())) reload();
                }
            }, filter, Context.RECEIVER_EXPORTED);
            listening = true;
        }
        refreshSelection();
    }

    private void refreshSelection() {
        boolean sync = "1".equals(Conf.get(NcBackgroundImage.SYNC_CONTROL_CENTER, "0"));
        if (sync != syncControlCenter) {
            syncControlCenter = sync;
            removeLayer();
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
        request++;
        drawable = null;
        removeLayer();
        loading = false;
        load();
    }

    private void load() {
        FrameLayout panel = shade.get();
        Source current = source;
        if (panel == null || loading || NcBackgroundImage.SYSTEM.equals(current.mode())) return;
        loading = true;
        int generation = ++request;
        Context context = panel.getContext();
        NcBackgroundImage.IO.execute(() -> {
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
                    BackgroundSurface image = layer.get();
                    if (image != null) image.setImageDrawable(loaded);
                    show();
                }
            });
        });
    }

    private void show() {
        BackgroundSurface image = layer.get();
        boolean coverPage = page == NOTIFICATIONS || (syncControlCenter && page == CONTROL_CENTER);
        boolean open = drawable != null && coverPage && barState == SHADE_STATE && progress > 0f;
        if (drawable != null && image == null) {
            FrameLayout panel = shade.get();
            FrameLayout parent = syncControlCenter ? panelHolder.get() : panel;
            if (parent == null) return;
            image = new BackgroundSurface(parent.getContext());
            image.setVisibility(View.INVISIBLE);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            image.setImageDrawable(drawable);
            int index = syncControlCenter ? sharedLayerIndex(parent, panel) : 0;
            parent.addView(image, index, new FrameLayout.LayoutParams(-1, -1));
            layer = new WeakReference<>(image);
        }
        if (image != null) {
            image.setAlpha(progress);
            image.setVisibility(open ? View.VISIBLE : View.INVISIBLE);
        }
    }

    private int sharedLayerIndex(FrameLayout holder, View notificationPanel) {
        // 公共底图放在两页内容下面，横滑切页时两边继续共用同一张图。
        for (int i = 0; i < holder.getChildCount(); i++) {
            View child = holder.getChildAt(i);
            if (child == notificationPanel || CONTROL_CENTER_WINDOW.equals(child.getClass().getName())) return i;
        }
        return holder.getChildCount();
    }

    private void removeLayer() {
        BackgroundSurface image = layer.get();
        if (image != null && image.getParent() instanceof FrameLayout panel) panel.removeView(image);
        layer.clear();
    }

    private final class BackgroundSurface extends SurfaceView implements SurfaceHolder.Callback {
        private Drawable image;
        private Bitmap frame;
        private Object recordingRoot;
        private int frameWidth, frameHeight, frameRequest;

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

        private void publishFrame() {
            if (glassBackdrop == null || recordingRoot == null || frame == null) return;
            try {
                glassBackdrop.set(this, recordingRoot, frame);
                invalidate();
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "nc glass backdrop failed", e);
            }
        }

        @Override public void surfaceDestroyed(SurfaceHolder holder) {
            if (recordingRoot == null) return;
            if (glassBackdrop != null) glassBackdrop.clear(this);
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
            try {
                NcBackgroundImage.drawBackground(canvas, image);
            } finally {
                holder.unlockCanvasAndPost(canvas);
            }
            return true;
        }
    }
}
