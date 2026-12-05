package io.luze0y.islandglass;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.Paint;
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
    private static final int THUMB_MAX_EDGE = 480;
    private static final int BLUR_MAX_EDGE = 240;
    private static final int BLEND_ALPHA_STEP = 8;
    // 实测 V2425A 原生 VivoDynamicBlurBg 在暗色应用、中暗部与亮色天空下的暗化拟合（|ΔY| <= 1.6）。
    private static final int CC_SCRIM_COLOR = Color.argb(159, 14, 14, 14);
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
    private Method shbClosedMethod;
    private Method shbSecureMethod;
    private Method shbGetHbMethod;
    private Method shbGetCsMethod;
    private boolean snapshotAvailable;
    private static volatile Object activeRenderer;
    private HookHandle commitHook;
    private final Slot staticSlotA = new Slot();
    private final Slot staticSlotB = new Slot();
    private final Slot blendSlotA = new Slot();
    private final Slot blendSlotB = new Slot();
    private volatile Slot input;
    private long texture = Long.MIN_VALUE;
    private boolean useStaticA;
    private boolean useBlendA;

    private final Object blendLock = new Object();
    private final Paint copyPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint workerCopyPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint workerBlendPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect thumbRect = new Rect();
    private final Rect blurRect = new Rect();
    private final Rect fullRect = new Rect();
    private final Rect workerFullRect = new Rect();
    private int thumbWidth, thumbHeight;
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
            snapshotAvailable = true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            snapshotAvailable = false;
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
        if (existing != null && existing.matches(owner, render, callback, bitmap)) {
            activeRenderer = render;
            return;
        }
        ensureCommitHook(callback);
        synchronized (blendLock) {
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

    boolean captureTransitionBase(Object root, Bitmap ncFrame) {
        if (!snapshotAvailable || root == null || ncFrame == null || ncFrame.isRecycled()) return false;
        try {
            Object render = renderer.invoke(root);
            if (render == null) return false;
            return captureFromRender(render, ncFrame);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    boolean setBlended(Object owner, Object root, Bitmap ncFrame, float ncAlpha) throws ReflectiveOperationException {
        if (!snapshotAvailable || ncFrame == null || ncFrame.isRecycled()) return false;
        Object render = renderer.invoke(root);
        if (render == null) return false;
        Object callback = commit.get(render);
        if (callback == null) return false;
        if (!ccThumbReady && !captureFromRender(render, ncFrame)) {
            return false;
        }
        ensureTransitionBuffers(ncFrame);
        if (ccThumb == null || blendA == null || blendB == null) return false;

        int alphaInt = Math.max(0, Math.min(255, Math.round(ncAlpha * 255f)));
        ensureCommitHook(callback);

        synchronized (blendLock) {
            // CC -> NC 首帧（alpha=0）同步渲染一次全分辨率 ccThumb，确保在抑制原生模糊前首帧玻璃折射即就绪。
            if (renderedAlpha == -1 && alphaInt == 0 && !blendRunning) {
                useBlendA = !useBlendA;
                Bitmap target = useBlendA ? blendA : blendB;
                Canvas canvas = useBlendA ? blendCanvasA : blendCanvasB;
                Slot next = useBlendA ? blendSlotA : blendSlotB;
                canvas.drawBitmap(ccThumb, null, fullRect, copyPaint);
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
                canvas.drawBitmap(cc, null, workerFullRect, workerCopyPaint);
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
            Object result = chain.proceed();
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

    private boolean captureFromRender(Object render, Bitmap ncFrame) {
        Bitmap hwBitmap = null;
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
            float blurFactor = readBgBlurFactor();
            if (blurFactor <= 0.12f) {
                ccCanvas.drawBitmap(soft, null, thumbRect, copyPaint);
            } else {
                blurSmallCanvas.drawBitmap(soft, null, blurRect, copyPaint);
                int passes;
                int radius;
                if (blurFactor <= 0.40f) {
                    passes = 1;
                    radius = 1;
                } else if (blurFactor <= 0.70f) {
                    passes = 2;
                    radius = 2;
                } else if (blurFactor <= 1.05f) {
                    passes = 3;
                    radius = 3;
                } else {
                    passes = 3;
                    radius = 4;
                }
                boxBlurInPlace(blurSmall, blurPixels, blurScratch, blurWidth, blurHeight, passes, radius);
                ccCanvas.drawBitmap(blurSmall, null, thumbRect, copyPaint);
            }
            ccCanvas.drawColor(CC_SCRIM_COLOR);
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

    private static float readBgBlurFactor() {
        if ("0".equals(Conf.get("persist.land.sysglass", "1").trim())) return 1f;
        try {
            float v = Float.parseFloat(Conf.get("persist.land.sysglass_bg_blur", "1").trim());
            if (!Float.isFinite(v)) return 1f;
            return Math.max(0f, Math.min(1.2f, v));
        } catch (RuntimeException ignored) {
            return 1f;
        }
    }

    private static void boxBlurInPlace(Bitmap target, int[] pixels, int[] scratch, int w, int h, int passes, int r) {
        if (w <= 1 || h <= 1 || passes <= 0 || r <= 0) return;
        target.getPixels(pixels, 0, w, 0, 0, w, h);
        final int div = r * 2 + 1;
        for (int pass = 0; pass < passes; pass++) {
            for (int y = 0; y < h; y++) {
                int row = y * w;
                int first = pixels[row];
                int sr = (r + 1) * ((first >>> 16) & 0xff);
                int sg = (r + 1) * ((first >>> 8) & 0xff);
                int sb = (r + 1) * (first & 0xff);
                for (int i = 1; i <= r; i++) {
                    int c = pixels[row + Math.min(i, w - 1)];
                    sr += (c >>> 16) & 0xff;
                    sg += (c >>> 8) & 0xff;
                    sb += c & 0xff;
                }
                for (int x = 0; x < w; x++) {
                    scratch[row + x] = 0xff000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                    int add = pixels[row + Math.min(x + r + 1, w - 1)];
                    int sub = pixels[row + Math.max(x - r, 0)];
                    sr += ((add >>> 16) & 0xff) - ((sub >>> 16) & 0xff);
                    sg += ((add >>> 8) & 0xff) - ((sub >>> 8) & 0xff);
                    sb += (add & 0xff) - (sub & 0xff);
                }
            }
            for (int x = 0; x < w; x++) {
                int first = scratch[x];
                int sr = (r + 1) * ((first >>> 16) & 0xff);
                int sg = (r + 1) * ((first >>> 8) & 0xff);
                int sb = (r + 1) * (first & 0xff);
                for (int i = 1; i <= r; i++) {
                    int c = scratch[Math.min(i, h - 1) * w + x];
                    sr += (c >>> 16) & 0xff;
                    sg += (c >>> 8) & 0xff;
                    sb += c & 0xff;
                }
                for (int y = 0; y < h; y++) {
                    pixels[y * w + x] = 0xff000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                    int add = scratch[Math.min(y + r + 1, h - 1) * w + x];
                    int sub = scratch[Math.max(y - r, 0) * w + x];
                    sr += ((add >>> 16) & 0xff) - ((sub >>> 16) & 0xff);
                    sg += ((add >>> 8) & 0xff) - ((sub >>> 8) & 0xff);
                    sb += (add & 0xff) - (sub & 0xff);
                }
            }
        }
        target.setPixels(pixels, 0, w, 0, 0, w, h);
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
        float scale = Math.min(1f, THUMB_MAX_EDGE / (float) Math.max(fw, fh));
        int tw = Math.max(1, Math.round(fw * scale));
        int th = Math.max(1, Math.round(fh * scale));
        float bScale = Math.min(1f, BLUR_MAX_EDGE / (float) Math.max(fw, fh));
        int bw = Math.max(1, Math.round(fw * bScale));
        int bh = Math.max(1, Math.round(fh * bScale));

        Bitmap newBlur = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888, false);
        Bitmap newCc = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888, false);
        Bitmap newA = Bitmap.createBitmap(fw, fh, Bitmap.Config.ARGB_8888, false);
        Bitmap newB = Bitmap.createBitmap(fw, fh, Bitmap.Config.ARGB_8888, false);
        synchronized (blendLock) {
            fullWidth = fw;
            fullHeight = fh;
            fullRect.set(0, 0, fw, fh);
            thumbWidth = tw;
            thumbHeight = th;
            thumbRect.set(0, 0, tw, th);
            blurWidth = bw;
            blurHeight = bh;
            blurRect.set(0, 0, bw, bh);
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
            thumbWidth = thumbHeight = 0;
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
