package io.github.luze0y.fucsuperx;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RenderNode;
import android.hardware.HardwareBuffer;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Deque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedInterface.HookHandle;
import io.github.libxposed.api.XposedModule;

/** 把通知中心的静态背景直接交给原生玻璃合成器，并在 CC <-> NC 横滑期间提供全分辨率异步 ping-pong 过渡底图。 */
final class NcGlassBackdrop {
    private static final String TAG = "FucSuperX";
    private static final int WORK_MAX_EDGE = 1400;
    private static final int WORK_MIN_EDGE = 160;
    private static final int MAX_GAUSS_RADIUS = 8;
    private static final int WEIGHT_SHIFT = 12;
    private static final int WEIGHT_SUM = 1 << WEIGHT_SHIFT;
    private static final int WEIGHT_HALF = WEIGHT_SUM >> 1;
    private static final int BLEND_ALPHA_STEP = 8;
    // VivoBlurRender 按 GPU_NORMALIZATION_WIDTH=1024 归一化模糊半径；
    // V2425A 实测 mBlurRadius=0.048（1260px 宽）扣除双线性缩放贡献后对应高斯基准系数 42.0。
    private static final float GPU_NORM_WIDTH = 1024f;
    private static final float SIGMA_AT_UNIT_RADIUS_1024 = 42.0f;
    private static final float DIRECT_COPY_SIGMA_THRESHOLD = 0.70f;
    private static final float TARGET_WORK_SIGMA = 2.0f;
    private static final float RESAMPLE_SIGMA_COEFF = 0.65f;
    // V2425A 无损实测 VivoDynamicBlurBg 实际压暗曲线：C_out = NATIVE_DARKEN_GAIN * (1 - mDarkenPercent) * C_in
    // （零黑位抬升，Home mDarkenPercent=0.56 与 Settings mDarkenPercent=0.678 下全阶 MAE <= 0.28 / 255）。
    private static final float DEFAULT_CC_DARKEN_PERCENT = 0.56f;
    private static final float NATIVE_DARKEN_GAIN = 0.987f;
    private static final ExecutorService BLEND_IO = Executors.newSingleThreadExecutor();

    private static final class Slot {
        Object owner;
        Object renderer;
        Object callback;
        Bitmap bitmap;
        long texture;

        boolean matches(Object owner, Object renderer, Object callback, Bitmap bitmap) {
            return this.owner == owner && this.renderer == renderer
                    && this.callback == callback && this.bitmap == bitmap;
        }

        void assign(Object owner, Object renderer, Object callback, Bitmap bitmap, long texture) {
            this.owner = owner;
            this.renderer = renderer;
            this.callback = callback;
            this.bitmap = bitmap;
            this.texture = texture;
        }

        void clear() {
            owner = null;
            renderer = null;
            callback = null;
            bitmap = null;
        }
    }

    private final XposedModule module;
    private final Method renderer;
    private final Field commit;
    private final Field blurRoot;
    private final Method background;
    private Field bufferLockField;
    private Field pendingBuffersField;
    private Field preservedBufferField;
    private Field pendingItemBufferField;
    private Field renderStateField;
    private Field stateTexIdField;
    private Field stateBlurredBgField;
    private Field stateLayerDirtyField;
    private Method shbClosedMethod;
    private Method shbSecureMethod;
    private Method shbGetHbMethod;
    private Method shbGetCsMethod;
    private Method shbBlockIndexMethod;
    private Method shbCurrentSizeMethod;
    private Method getNpuSingleHeightMethod;
    private boolean snapshotAvailable;
    private boolean handoffStateAvailable;
    private static volatile Object activeRenderer;
    private HookHandle commitHook;
    private final Slot staticSlotA = new Slot();
    private final Slot staticSlotB = new Slot();
    private final Slot blendSlotA = new Slot();
    private final Slot blendSlotB = new Slot();
    private volatile Slot input;
    private volatile boolean handoffPending;
    private volatile boolean handoffRequireBlurredBg;
    private volatile int handoffMinCommits;
    private volatile Runnable handoffOnReady;
    private long texture = Long.MIN_VALUE;
    private boolean useStaticA;
    private boolean useBlendA;

    private final Object blendLock = new Object();
    private final Paint copyPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint workerCopyPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint workerBlendPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect srcCropRect = new Rect();
    private final Rect workSubRect = new Rect();
    private final Rect fullRect = new Rect();
    private final Rect workerFullRect = new Rect();
    private final int[] gaussWeights = new int[MAX_GAUSS_RADIUS + 1];
    private final double[] gaussRaw = new double[MAX_GAUSS_RADIUS + 1];
    private int blurWidth, blurHeight;
    private int fullWidth, fullHeight;
    private Bitmap blurSmall;
    private Canvas blurSmallCanvas;
    private int[] blurPixels;
    private int[] blurScratch;
    private Bitmap ccThumb;
    private Canvas ccCanvas;
    private Bitmap blendA;
    private Canvas blendCanvasA;
    private Bitmap blendB;
    private Canvas blendCanvasB;
    private volatile boolean ccThumbReady;

    private int sessionGen;
    private int pendingAlpha = -1;
    private int renderedAlpha = -1;
    private boolean blendRunning;
    private Object pendingOwner;
    private Object pendingRender;
    private Object pendingCallback;
    private Bitmap pendingNcFrame;
    private final Runnable blendWorker = this::drainBlendLoop;

    NcGlassBackdrop(XposedModule module, Class<?> root) throws ReflectiveOperationException {
        this.module = module;
        renderer = root.getMethod("getVivoBlurRender");
        Class<?> render = Class.forName("android.view.blur.VivoBlurRender");
        commit = render.getDeclaredField("mCommitBlurContext");
        blurRoot = render.getDeclaredField("mBlurManagerId");
        commit.setAccessible(true);
        blurRoot.setAccessible(true);
        background = RenderNode.class.getMethod("setBackgroundBuffer", long.class, long.class,
                int.class, HardwareBuffer.class, int.class, float.class, boolean.class, Bitmap.class, boolean.class);
        initSnapshotReflection(render);
    }

    private void initSnapshotReflection(Class<?> render) {
        try {
            bufferLockField = render.getDeclaredField("mBufferLock");
            pendingBuffersField = render.getDeclaredField("mPendingBuffers");
            preservedBufferField = render.getDeclaredField("mPreservedHardwareBuffer");
            bufferLockField.setAccessible(true);
            pendingBuffersField.setAccessible(true);
            preservedBufferField.setAccessible(true);

            Class<?> pendingClass = Class.forName("android.view.blur.VivoBlurRender$PendingBuffer");
            pendingItemBufferField = pendingClass.getDeclaredField("buffer");
            pendingItemBufferField.setAccessible(true);

            Class<?> shbClass = Class.forName("com.vivo.blur.LayerRecorder$ScreenshotHardwareBuffer");
            shbClosedMethod = shbClass.getMethod("closed");
            shbSecureMethod = shbClass.getMethod("containsSecureLayers");
            shbGetHbMethod = shbClass.getMethod("getHardwareBuffer");
            shbGetCsMethod = shbClass.getMethod("getColorSpace");
            try {
                shbBlockIndexMethod = shbClass.getMethod("getBlockIndexForNPU");
                shbCurrentSizeMethod = shbClass.getMethod("getCurrentSizeForNPU");
                getNpuSingleHeightMethod = render.getDeclaredMethod("getNpuSingleBufferHeight");
                getNpuSingleHeightMethod.setAccessible(true);
            } catch (ReflectiveOperationException ignored) {
                shbBlockIndexMethod = null;
                shbCurrentSizeMethod = null;
                getNpuSingleHeightMethod = null;
            }
            try {
                Field stateField = render.getDeclaredField("mState");
                stateField.setAccessible(true);
                Class<?> stateClass = stateField.getType();
                Field texId = stateClass.getDeclaredField("mBackgroundTextureId");
                Field blurredBg = stateClass.getDeclaredField("mBlurredBackground");
                Field layerDirty = stateClass.getDeclaredField("mLayerDirtyOnce");
                texId.setAccessible(true);
                blurredBg.setAccessible(true);
                layerDirty.setAccessible(true);
                renderStateField = stateField;
                stateTexIdField = texId;
                stateBlurredBgField = blurredBg;
                stateLayerDirtyField = layerDirty;
                handoffStateAvailable = true;
            } catch (ReflectiveOperationException ignored) {
                renderStateField = null;
                stateTexIdField = null;
                stateBlurredBgField = null;
                stateLayerDirtyField = null;
                handoffStateAvailable = false;
            }
            snapshotAvailable = true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            snapshotAvailable = false;
            handoffStateAvailable = false;
            Log.w(TAG, "nc glass transition snapshot unavailable", e);
        }
    }

    static boolean hasActiveBackdrop(Object render) {
        return render != null && activeRenderer == render;
    }

    void set(Object owner, Object root, Bitmap bitmap) throws ReflectiveOperationException {
        if (bitmap == null || bitmap.isRecycled()) return;
        Object render = renderer.invoke(root);
        if (render == null) return;
        Object callback = commit.get(render);
        if (callback == null) return;
        Slot existing = input;
        if (!handoffPending && existing != null && existing.matches(owner, render, callback, bitmap)) {
            activeRenderer = render;
            return;
        }
        ensureCommitHook(callback);
        synchronized (blendLock) {
            handoffPending = false;
            handoffOnReady = null;
            sessionGen++;
            pendingAlpha = -1;
            renderedAlpha = -1;
            pendingOwner = pendingRender = pendingCallback = null;
            pendingNcFrame = null;
            useStaticA = !useStaticA;
            Slot next = useStaticA ? staticSlotA : staticSlotB;
            next.assign(owner, render, callback, bitmap, ++texture);
            input = next;
        }
        activeRenderer = render;
    }

    /**
     * 进入 CC 交接等待态：在原生 LayerRecorder/NPU 完成首帧提交前继续由 onBlurCommit 注入 fallbackBitmap，
     * 避免 initLrState 清零 mBackgroundTextureId 导致的 1 帧控制中心磁贴玻璃断档；
     * 一旦原生有效 HardwareBuffer 提交，立即无缝放行并触发 onNativeCommitted。
     */
    boolean beginNativeHandoff(Object owner, Object root, Bitmap fallbackBitmap,
            boolean requireBlurredBg, Runnable onNativeCommitted) throws ReflectiveOperationException {
        if (fallbackBitmap == null || fallbackBitmap.isRecycled()) return false;
        Object render = renderer.invoke(root);
        if (render == null) return false;
        Object callback = commit.get(render);
        if (callback == null) return false;
        ensureCommitHook(callback);
        synchronized (blendLock) {
            sessionGen++;
            pendingAlpha = -1;
            renderedAlpha = -1;
            pendingOwner = pendingRender = pendingCallback = null;
            pendingNcFrame = null;
            Slot existing = input;
            if (existing == null || !existing.matches(owner, render, callback, fallbackBitmap)) {
                useStaticA = !useStaticA;
                Slot next = useStaticA ? staticSlotA : staticSlotB;
                next.assign(owner, render, callback, fallbackBitmap, ++texture);
                input = next;
            }
            handoffRequireBlurredBg = requireBlurredBg;
            // 非 NPU 或无状态字段场景至少保留 1 帧等待，防止旧帧抢跑。
            handoffMinCommits = (handoffStateAvailable && requireBlurredBg) ? 0 : 1;
            handoffOnReady = onNativeCommitted;
            handoffPending = true;
        }
        activeRenderer = render;
        return true;
    }

    void cancelNativeHandoff() {
        synchronized (blendLock) {
            handoffPending = false;
            handoffOnReady = null;
            handoffMinCommits = 0;
        }
    }

    boolean captureTransitionBase(Object root, Bitmap ncFrame, float targetCcBlurRadius, float targetCcDarkenPercent) {
        if (!snapshotAvailable || root == null || ncFrame == null || ncFrame.isRecycled()) return false;
        try {
            Object render = renderer.invoke(root);
            if (render == null) return false;
            return captureFromRender(render, ncFrame, targetCcBlurRadius, targetCcDarkenPercent);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    boolean setBlended(Object owner, Object root, Bitmap ncFrame, float ncAlpha,
            float targetCcBlurRadius, float targetCcDarkenPercent)
            throws ReflectiveOperationException {
        if (!snapshotAvailable || ncFrame == null || ncFrame.isRecycled()) return false;
        Object render = renderer.invoke(root);
        if (render == null) return false;
        Object callback = commit.get(render);
        if (callback == null) return false;
        if (!ccThumbReady && !captureFromRender(render, ncFrame, targetCcBlurRadius, targetCcDarkenPercent)) {
            return false;
        }
        ensureTransitionBuffers(ncFrame);
        if (ccThumb == null || blendA == null || blendB == null) return false;

        int alphaInt = Math.max(0, Math.min(255, Math.round(ncAlpha * 255f)));
        ensureCommitHook(callback);

        synchronized (blendLock) {
            handoffPending = false;
            handoffOnReady = null;
            // CC -> NC 首帧（alpha=0）同步渲染一次全分辨率 ccThumb，确保在抑制原生模糊前首帧玻璃折射即就绪。
            if (renderedAlpha == -1 && alphaInt == 0 && !blendRunning) {
                useBlendA = !useBlendA;
                Bitmap target = useBlendA ? blendA : blendB;
                Canvas canvas = useBlendA ? blendCanvasA : blendCanvasB;
                Slot next = useBlendA ? blendSlotA : blendSlotB;
                if (ccThumb.getWidth() == fullWidth && ccThumb.getHeight() == fullHeight) {
                    canvas.drawBitmap(ccThumb, 0f, 0f, copyPaint);
                } else {
                    canvas.drawBitmap(ccThumb, null, fullRect, copyPaint);
                }
                next.assign(owner, render, callback, target, ++texture);
                input = next;
                renderedAlpha = 0;
                activeRenderer = render;
                return true;
            }
            if (pendingAlpha < 0 && renderedAlpha >= 0 && alphaInt != 0 && alphaInt != 255
                    && Math.abs(alphaInt - renderedAlpha) < BLEND_ALPHA_STEP) {
                Slot existing = input;
                if (existing != null && (existing == blendSlotA || existing == blendSlotB)
                        && existing.owner == owner && existing.renderer == render && existing.callback == callback) {
                    activeRenderer = render;
                    return true;
                }
            }
            pendingAlpha = alphaInt;
            pendingOwner = owner;
            pendingRender = render;
            pendingCallback = callback;
            pendingNcFrame = ncFrame;
            if (!blendRunning) {
                blendRunning = true;
                BLEND_IO.execute(blendWorker);
            }
        }
        return true;
    }

    void resetTransition() {
        synchronized (blendLock) {
            sessionGen++;
            ccThumbReady = false;
            pendingAlpha = -1;
            renderedAlpha = -1;
            pendingOwner = pendingRender = pendingCallback = null;
            pendingNcFrame = null;
        }
    }

    Bitmap getTransitionBase() {
        return ccThumbReady && ccThumb != null && !ccThumb.isRecycled() ? ccThumb : null;
    }

    boolean hasTransitionBase() {
        return getTransitionBase() != null;
    }

    void clear(Object owner) {
        synchronized (blendLock) {
            handoffPending = false;
            handoffOnReady = null;
            handoffMinCommits = 0;
            sessionGen++;
            pendingAlpha = -1;
            renderedAlpha = -1;
            pendingOwner = pendingRender = pendingCallback = null;
            pendingNcFrame = null;
            Slot current = input;
            if (current != null && current.owner == owner) {
                input = null;
                if (activeRenderer == current.renderer) activeRenderer = null;
            }
        }
    }

    void stop() {
        synchronized (blendLock) {
            handoffPending = false;
            handoffOnReady = null;
            handoffMinCommits = 0;
            sessionGen++;
            pendingAlpha = -1;
            renderedAlpha = -1;
            pendingOwner = pendingRender = pendingCallback = null;
            pendingNcFrame = null;
            Slot current = input;
            input = null;
            ccThumbReady = false;
            if (current != null && activeRenderer == current.renderer) activeRenderer = null;
            staticSlotA.clear();
            staticSlotB.clear();
            blendSlotA.clear();
            blendSlotB.clear();
        }
        recycleTransitionBuffers();
        if (commitHook != null) {
            commitHook.unhook();
            commitHook = null;
        }
    }

    private void drainBlendLoop() {
        while (true) {
            int gen;
            int targetAlpha;
            Object owner;
            Object render;
            Object callback;
            Bitmap ncFrame;
            Bitmap cc;
            Bitmap target;
            Canvas canvas;
            Slot nextSlot;
            int w;
            int h;
            synchronized (blendLock) {
                if (pendingAlpha < 0 || !ccThumbReady || ccThumb == null || blendA == null || blendB == null) {
                    blendRunning = false;
                    return;
                }
                if (pendingAlpha == renderedAlpha) {
                    pendingAlpha = -1;
                    blendRunning = false;
                    return;
                }
                gen = sessionGen;
                targetAlpha = pendingAlpha;
                pendingAlpha = -1;
                owner = pendingOwner;
                render = pendingRender;
                callback = pendingCallback;
                ncFrame = pendingNcFrame;
                cc = ccThumb;
                w = fullWidth;
                h = fullHeight;
                useBlendA = !useBlendA;
                target = useBlendA ? blendA : blendB;
                canvas = useBlendA ? blendCanvasA : blendCanvasB;
                nextSlot = useBlendA ? blendSlotA : blendSlotB;
            }
            if (ncFrame == null || ncFrame.isRecycled() || cc.isRecycled() || target.isRecycled()) {
                synchronized (blendLock) {
                    blendRunning = false;
                }
                return;
            }
            try {
                workerFullRect.set(0, 0, w, h);
                if (cc.getWidth() == w && cc.getHeight() == h) {
                    canvas.drawBitmap(cc, 0f, 0f, workerCopyPaint);
                } else {
                    canvas.drawBitmap(cc, null, workerFullRect, workerCopyPaint);
                }
                if (targetAlpha > 0) {
                    workerBlendPaint.setAlpha(targetAlpha);
                    if (ncFrame.getWidth() == w && ncFrame.getHeight() == h) {
                        canvas.drawBitmap(ncFrame, 0f, 0f, workerBlendPaint);
                    } else {
                        canvas.drawBitmap(ncFrame, null, workerFullRect, workerBlendPaint);
                    }
                }
            } catch (RuntimeException e) {
                synchronized (blendLock) {
                    blendRunning = false;
                }
                return;
            }
            synchronized (blendLock) {
                if (gen != sessionGen) continue;
                nextSlot.assign(owner, render, callback, target, ++texture);
                input = nextSlot;
                renderedAlpha = targetAlpha;
                activeRenderer = render;
            }
        }
    }

    private void ensureCommitHook(Object callback) throws ReflectiveOperationException {
        if (commitHook != null) return;
        Method onCommit = callback.getClass().getMethod("onBlurCommit", long.class);
        commitHook = module.hook(onCommit).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Slot pre = input;
            boolean handoff = handoffPending && pre != null && chain.getThisObject() == pre.callback;
            boolean nativeReady = handoff && isNativeReadyForCommit(pre.renderer);
            Object result = chain.proceed();
            if (handoff && nativeReady) {
                Runnable onReady = completeNativeHandoff(pre);
                if (onReady != null) onReady.run();
                return result;
            }
            Slot current = input;
            if (current == null || chain.getThisObject() != current.callback) return result;
            Bitmap bmp = current.bitmap;
            if (bmp == null || bmp.isRecycled()) return result;
            long ptr = (long) chain.getArg(0);
            if (ptr != 0 && ptr == blurRoot.getLong(current.renderer)) {
                // 走原生的位图输入路径，保留材质分组、折射和高光。
                background.invoke(null, ptr, current.texture, 0, null, 0, 1f, false, bmp, false);
            }
            return result;
        });
    }

    private boolean isNativeReadyForCommit(Object render) {
        int minLeft = handoffMinCommits;
        if (minLeft > 0) {
            handoffMinCommits = minLeft - 1;
            return false;
        }
        if (!handoffStateAvailable || !snapshotAvailable || render == null) return true;
        try {
            Object state = renderStateField.get(render);
            if (state == null) return false;
            if (handoffRequireBlurredBg && !stateBlurredBgField.getBoolean(state)) return false;
            if (stateTexIdField.getLong(state) == 0L) return false;
            if (!stateLayerDirtyField.getBoolean(state)) return false;
            Object lock = bufferLockField.get(render);
            if (lock == null) return false;
            synchronized (lock) {
                Object queueObj = pendingBuffersField.get(render);
                if (queueObj instanceof Deque<?> deque && !deque.isEmpty()) {
                    Object pending = deque.peekLast();
                    if (pending != null) {
                        Object shb = pendingItemBufferField.get(pending);
                        if (shb != null && !(Boolean) shbClosedMethod.invoke(shb)) {
                            HardwareBuffer hb = (HardwareBuffer) shbGetHbMethod.invoke(shb);
                            if (hb != null && !hb.isClosed()) return true;
                        }
                    }
                }
                HardwareBuffer preserved = (HardwareBuffer) preservedBufferField.get(render);
                return preserved != null && !preserved.isClosed();
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return true;
        }
    }

    private Runnable completeNativeHandoff(Slot expected) {
        synchronized (blendLock) {
            if (!handoffPending || input != expected) return null;
            handoffPending = false;
            handoffMinCommits = 0;
            Runnable cb = handoffOnReady;
            handoffOnReady = null;
            input = null;
            if (expected != null && activeRenderer == expected.renderer) activeRenderer = null;
            return cb;
        }
    }

    private boolean captureFromRender(Object render, Bitmap ncFrame,
            float targetCcBlurRadius, float targetCcDarkenPercent) {
        Bitmap hwBitmap = null;
        int npuBlockIndex = -1;
        int npuSingleHeight = 0;
        int npuCropW = 0;
        int npuCropH = 0;
        try {
            Object lock = bufferLockField.get(render);
            if (lock == null) return false;
            synchronized (lock) {
                Object queueObj = pendingBuffersField.get(render);
                if (queueObj instanceof Deque<?> deque && !deque.isEmpty()) {
                    Object pending = deque.peekLast();
                    if (pending != null) {
                        Object shb = pendingItemBufferField.get(pending);
                        if (shb != null && !(Boolean) shbClosedMethod.invoke(shb)
                                && !(Boolean) shbSecureMethod.invoke(shb)) {
                            HardwareBuffer hb = (HardwareBuffer) shbGetHbMethod.invoke(shb);
                            if (hb != null && !hb.isClosed()) {
                                ColorSpace cs = (ColorSpace) shbGetCsMethod.invoke(shb);
                                hwBitmap = Bitmap.wrapHardwareBuffer(hb, cs);
                                if (hwBitmap != null && shbBlockIndexMethod != null) {
                                    int idx = (Integer) shbBlockIndexMethod.invoke(shb);
                                    if (idx >= 0) {
                                        npuBlockIndex = idx;
                                        if (getNpuSingleHeightMethod != null) {
                                            npuSingleHeight = (Integer) getNpuSingleHeightMethod.invoke(render);
                                        }
                                        if (shbCurrentSizeMethod != null) {
                                            Object pt = shbCurrentSizeMethod.invoke(shb);
                                            if (pt instanceof Point p) {
                                                npuCropW = p.x;
                                                npuCropH = p.y;
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (hwBitmap == null) {
                    HardwareBuffer preserved = (HardwareBuffer) preservedBufferField.get(render);
                    if (preserved != null && !preserved.isClosed()) {
                        hwBitmap = Bitmap.wrapHardwareBuffer(preserved, null);
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
        if (hwBitmap == null) return false;

        Bitmap soft = null;
        try {
            soft = hwBitmap.copy(Bitmap.Config.ARGB_8888, false);
            if (soft == null) return false;
            ensureTransitionBuffers(ncFrame);
            if (ccCanvas == null || blurSmallCanvas == null || blurSmall == null) return false;
            synchronized (blendLock) {
                sessionGen++;
                pendingAlpha = -1;
                renderedAlpha = -1;
            }
            resolveSourceCrop(soft, npuBlockIndex, npuSingleHeight, npuCropW, npuCropH, srcCropRect);
            float effectiveRadius = Float.isFinite(targetCcBlurRadius)
                    ? Math.max(0f, Math.min(1f, targetCcBlurRadius))
                    : 0.16f;
            float sigmaScreen = effectiveRadius * SIGMA_AT_UNIT_RADIUS_1024
                    * (Math.min(fullWidth, fullHeight) / GPU_NORM_WIDTH);
            if (sigmaScreen <= DIRECT_COPY_SIGMA_THRESHOLD) {
                ccCanvas.drawBitmap(soft, srcCropRect, fullRect, copyPaint);
            } else {
                float maxScale = blurWidth / (float) fullWidth;
                float minScale = Math.min(maxScale, WORK_MIN_EDGE / (float) Math.max(fullWidth, fullHeight));
                float workScale = Math.max(minScale, Math.min(maxScale, TARGET_WORK_SIGMA / sigmaScreen));
                int ww = Math.max(2, Math.min(blurWidth, Math.round(fullWidth * workScale)));
                int wh = Math.max(2, Math.min(blurHeight, Math.round(fullHeight * workScale)));
                float actualScale = ww / (float) fullWidth;
                float sigmaResamp = RESAMPLE_SIGMA_COEFF * Math.max(0f, (1f / actualScale) - 1f);
                float sigmaRem = (float) Math.sqrt(Math.max(0f, sigmaScreen * sigmaScreen - sigmaResamp * sigmaResamp));
                float sigmaWork = sigmaRem * actualScale;
                workSubRect.set(0, 0, ww, wh);
                blurSmallCanvas.drawBitmap(soft, srcCropRect, workSubRect, copyPaint);
                if (sigmaWork > 0.25f) {
                    gaussianBlurRegionInPlace(blurSmall, blurPixels, blurScratch, gaussWeights, gaussRaw,
                            ww, wh, blurWidth, blurHeight, sigmaWork);
                } else {
                    padSubRectEdges(blurSmall, blurPixels, ww, wh, blurWidth, blurHeight);
                }
                ccCanvas.drawBitmap(blurSmall, workSubRect, fullRect, copyPaint);
            }
            float darken = Float.isFinite(targetCcDarkenPercent)
                    ? Math.max(0f, Math.min(1f, targetCcDarkenPercent))
                    : DEFAULT_CC_DARKEN_PERCENT;
            int scrimAlpha = Math.max(0, Math.min(255,
                    Math.round((1f - NATIVE_DARKEN_GAIN * (1f - darken)) * 255f)));
            if (scrimAlpha > 0) {
                ccCanvas.drawColor(Color.argb(scrimAlpha, 0, 0, 0));
            }
            synchronized (blendLock) {
                ccThumbReady = true;
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        } finally {
            hwBitmap.recycle();
            if (soft != null) soft.recycle();
        }
    }

    private static void resolveSourceCrop(Bitmap soft, int blockIndex, int singleHeight,
            int npuCropW, int npuCropH, Rect out) {
        int sw = soft.getWidth();
        int sh = soft.getHeight();
        if (blockIndex >= 0 && singleHeight > 0 && (blockIndex + 1) * singleHeight <= sh) {
            int top = blockIndex * singleHeight;
            int cw = (npuCropW > 0 && npuCropW <= sw) ? npuCropW : sw;
            int ch = (npuCropH > 0 && npuCropH <= singleHeight) ? npuCropH : singleHeight;
            out.set(0, top, cw, top + ch);
        } else {
            out.set(0, 0, sw, sh);
        }
    }

    private static void padSubRectEdges(Bitmap target, int[] pixels, int w, int h, int maxW, int maxH) {
        if (w >= maxW && h >= maxH) return;
        int padW = Math.min(maxW, w + 1);
        int padH = Math.min(maxH, h + 1);
        target.getPixels(pixels, 0, padW, 0, 0, w, h);
        if (padW > w) {
            for (int y = 0; y < h; y++) {
                int row = y * padW;
                pixels[row + w] = pixels[row + w - 1];
            }
        }
        if (padH > h) {
            System.arraycopy(pixels, (h - 1) * padW, pixels, h * padW, padW);
        }
        target.setPixels(pixels, 0, padW, 0, 0, padW, padH);
    }

    private static void gaussianBlurRegionInPlace(Bitmap target, int[] pixels, int[] scratch,
            int[] weights, double[] raw, int w, int h, int maxW, int maxH, float sigma) {
        if (w <= 1 || h <= 1 || sigma <= 0.25f) return;
        int r = Math.min(MAX_GAUSS_RADIUS, Math.max(1, (int) Math.ceil(2.2f * sigma)));
        float inv2s2 = 0.5f / (sigma * sigma);
        double sum = 1.0;
        raw[0] = 1.0;
        for (int i = 1; i <= r; i++) {
            double v = Math.exp(-(i * i) * inv2s2);
            raw[i] = v;
            sum += 2.0 * v;
        }
        int acc = 0;
        for (int i = 1; i <= r; i++) {
            int wi = Math.max(0, (int) Math.round(raw[i] / sum * WEIGHT_SUM));
            weights[i] = wi;
            acc += 2 * wi;
        }
        weights[0] = Math.max(1, WEIGHT_SUM - acc);

        int padW = Math.min(maxW, w + 1);
        int padH = Math.min(maxH, h + 1);
        target.getPixels(pixels, 0, w, 0, 0, w, h);

        // 水平卷积：pixels -> scratch
        int w0 = weights[0];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int c0 = pixels[row + x];
                int sr = ((c0 >>> 16) & 0xff) * w0;
                int sg = ((c0 >>> 8) & 0xff) * w0;
                int sb = (c0 & 0xff) * w0;
                if (x >= r && x < w - r) {
                    for (int k = 1; k <= r; k++) {
                        int wk = weights[k];
                        int cl = pixels[row + x - k];
                        int cr = pixels[row + x + k];
                        sr += (((cl >>> 16) & 0xff) + ((cr >>> 16) & 0xff)) * wk;
                        sg += (((cl >>> 8) & 0xff) + ((cr >>> 8) & 0xff)) * wk;
                        sb += ((cl & 0xff) + (cr & 0xff)) * wk;
                    }
                } else {
                    for (int k = 1; k <= r; k++) {
                        int wk = weights[k];
                        int cl = pixels[row + Math.max(0, x - k)];
                        int cr = pixels[row + Math.min(w - 1, x + k)];
                        sr += (((cl >>> 16) & 0xff) + ((cr >>> 16) & 0xff)) * wk;
                        sg += (((cl >>> 8) & 0xff) + ((cr >>> 8) & 0xff)) * wk;
                        sb += ((cl & 0xff) + (cr & 0xff)) * wk;
                    }
                }
                scratch[row + x] = 0xff000000
                        | (((sr + WEIGHT_HALF) >>> WEIGHT_SHIFT) << 16)
                        | (((sg + WEIGHT_HALF) >>> WEIGHT_SHIFT) << 8)
                        | ((sb + WEIGHT_HALF) >>> WEIGHT_SHIFT);
            }
        }

        // 垂直卷积：scratch -> pixels（按 padW 步长写入，顺便复制右/下 1px 边界防止双线性采样越界渗色）
        for (int y = 0; y < h; y++) {
            int dstRow = y * padW;
            boolean interiorY = y >= r && y < h - r;
            for (int x = 0; x < w; x++) {
                int c0 = scratch[y * w + x];
                int sr = ((c0 >>> 16) & 0xff) * w0;
                int sg = ((c0 >>> 8) & 0xff) * w0;
                int sb = (c0 & 0xff) * w0;
                if (interiorY) {
                    for (int k = 1; k <= r; k++) {
                        int wk = weights[k];
                        int cu = scratch[(y - k) * w + x];
                        int cd = scratch[(y + k) * w + x];
                        sr += (((cu >>> 16) & 0xff) + ((cd >>> 16) & 0xff)) * wk;
                        sg += (((cu >>> 8) & 0xff) + ((cd >>> 8) & 0xff)) * wk;
                        sb += ((cu & 0xff) + (cd & 0xff)) * wk;
                    }
                } else {
                    for (int k = 1; k <= r; k++) {
                        int wk = weights[k];
                        int cu = scratch[Math.max(0, y - k) * w + x];
                        int cd = scratch[Math.min(h - 1, y + k) * w + x];
                        sr += (((cu >>> 16) & 0xff) + ((cd >>> 16) & 0xff)) * wk;
                        sg += (((cu >>> 8) & 0xff) + ((cd >>> 8) & 0xff)) * wk;
                        sb += ((cu & 0xff) + (cd & 0xff)) * wk;
                    }
                }
                pixels[dstRow + x] = 0xff000000
                        | (((sr + WEIGHT_HALF) >>> WEIGHT_SHIFT) << 16)
                        | (((sg + WEIGHT_HALF) >>> WEIGHT_SHIFT) << 8)
                        | ((sb + WEIGHT_HALF) >>> WEIGHT_SHIFT);
            }
            if (padW > w) {
                pixels[dstRow + w] = pixels[dstRow + w - 1];
            }
        }
        if (padH > h) {
            System.arraycopy(pixels, (h - 1) * padW, pixels, h * padW, padW);
        }
        target.setPixels(pixels, 0, padW, 0, 0, padW, padH);
    }

    private void ensureTransitionBuffers(Bitmap ncFrame) {
        int fw = ncFrame.getWidth();
        int fh = ncFrame.getHeight();
        if (fw <= 0 || fh <= 0) return;
        if (fw == fullWidth && fh == fullHeight && ccThumb != null
                && blendA != null && blendB != null && blurSmall != null) {
            return;
        }
        Slot current = input;
        if (current == blendSlotA || current == blendSlotB) {
            input = null;
            if (activeRenderer == current.renderer) activeRenderer = null;
        }
        recycleTransitionBuffers();
        float bScale = Math.min(1f, WORK_MAX_EDGE / (float) Math.max(fw, fh));
        int bw = Math.max(2, Math.round(fw * bScale));
        int bh = Math.max(2, Math.round(fh * bScale));

        Bitmap newBlur = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888, false);
        Bitmap newCc = Bitmap.createBitmap(fw, fh, Bitmap.Config.ARGB_8888, false);
        Bitmap newA = Bitmap.createBitmap(fw, fh, Bitmap.Config.ARGB_8888, false);
        Bitmap newB = Bitmap.createBitmap(fw, fh, Bitmap.Config.ARGB_8888, false);
        synchronized (blendLock) {
            fullWidth = fw;
            fullHeight = fh;
            fullRect.set(0, 0, fw, fh);
            blurWidth = bw;
            blurHeight = bh;
            blurSmall = newBlur;
            blurSmallCanvas = new Canvas(newBlur);
            blurPixels = new int[bw * bh];
            blurScratch = new int[bw * bh];
            ccThumb = newCc;
            ccCanvas = new Canvas(newCc);
            blendA = newA;
            blendCanvasA = new Canvas(newA);
            blendB = newB;
            blendCanvasB = new Canvas(newB);
            ccThumbReady = false;
            pendingAlpha = -1;
            renderedAlpha = -1;
        }
    }

    private void recycleTransitionBuffers() {
        final Bitmap oldBlur;
        final Bitmap oldCc;
        final Bitmap oldA;
        final Bitmap oldB;
        synchronized (blendLock) {
            sessionGen++;
            pendingAlpha = -1;
            renderedAlpha = -1;
            pendingOwner = pendingRender = pendingCallback = null;
            pendingNcFrame = null;
            fullWidth = fullHeight = 0;
            blurWidth = blurHeight = 0;
            ccThumbReady = false;
            blurSmallCanvas = null;
            blurPixels = null;
            blurScratch = null;
            ccCanvas = null;
            blendCanvasA = null;
            blendCanvasB = null;
            oldBlur = blurSmall;
            oldCc = ccThumb;
            oldA = blendA;
            oldB = blendB;
            blurSmall = null;
            ccThumb = null;
            blendA = null;
            blendB = null;
        }
        if (oldBlur != null || oldCc != null || oldA != null || oldB != null) {
            // 在单线程 BLEND_IO 队尾释放旧位图，确保任何在途合成已退出，绝无 use-after-recycle。
            BLEND_IO.execute(() -> {
                if (oldBlur != null && !oldBlur.isRecycled()) oldBlur.recycle();
                if (oldCc != null && !oldCc.isRecycled()) oldCc.recycle();
                if (oldA != null && !oldA.isRecycled()) oldA.recycle();
                if (oldB != null && !oldB.isRecycled()) oldB.recycle();
            });
        }
    }
}
