package io.github.luze0y.fucsuperx;

import android.app.WallpaperManager;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.ParcelFileDescriptor;
import android.util.Size;

import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** 通知中心背景的存储键与位图解码。图片通过 LSPosed 的模块文件通道传送。 */
final class NcBackgroundImage {
    static final String MODE = "persist.land.nc_background_mode";
    static final String IMAGE = "persist.land.nc_background_image";
    static final String SYNC_CONTROL_CENTER = "persist.land.nc_background_sync_cc";
    static final String SYSTEM = "system", WALLPAPER = "wallpaper", CUSTOM = "custom";
    static final Executor IO = Executors.newSingleThreadExecutor();
    private static final int MAX_EDGE = 2880;
    private static final double MAX_PIXELS = 4_500_000;

    private NcBackgroundImage() {}

    static String file(String id) {
        return id != null && id.matches("[0-9a-f]{32}") ? "nc-bg-" + id + ".jpg" : null;
    }

    static Bitmap decode(ImageDecoder.Source source) throws IOException {
        return ImageDecoder.decodeBitmap(source, (decoder, info, ignored) -> {
            Size size = info.getSize();
            double scale = Math.min(1.0, Math.min(MAX_EDGE / (double) Math.max(size.getWidth(), size.getHeight()),
                    Math.sqrt(MAX_PIXELS / ((double) size.getWidth() * size.getHeight()))));
            if (scale < 1.0) {
                decoder.setTargetSize(Math.max(1, (int) (scale * size.getWidth())),
                        Math.max(1, (int) (scale * size.getHeight())));
            }
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
    }

    static AssetFileDescriptor asset(ParcelFileDescriptor file) throws IOException {
        if (file == null) throw new IOException("背景文件不可用");
        return new AssetFileDescriptor(file, 0, AssetFileDescriptor.UNKNOWN_LENGTH);
    }

    static void drawBackground(Canvas canvas, Drawable image) {
        int width = canvas.getWidth();
        int height = canvas.getHeight();
        if (width <= 0 || height <= 0) return;
        int iw = image.getIntrinsicWidth();
        int ih = image.getIntrinsicHeight();
        float scale = iw > 0 && ih > 0 ? Math.max(width / (float) iw, height / (float) ih) : 1f;
        int w = iw > 0 ? Math.round(iw * scale) : width;
        int h = ih > 0 ? Math.round(ih * scale) : height;
        int left = (width - w) / 2;
        int top = (height - h) / 2;
        if (image instanceof BitmapDrawable bitmapDrawable) {
            bitmapDrawable.setFilterBitmap(true);
        }
        canvas.drawColor(Color.BLACK);
        image.setBounds(left, top, left + w, top + h);
        image.draw(canvas);
    }

    static Bitmap rasterize(Context context, Drawable image, int width, int height) {
        Bitmap temp = null;
        if (image instanceof BitmapDrawable source) {
            Bitmap src = source.getBitmap();
            if (src != null && src.getConfig() == Bitmap.Config.HARDWARE) {
                temp = src.copy(Bitmap.Config.ARGB_8888, false);
                if (temp == null) return null;
                image = new BitmapDrawable(context.getResources(), temp);
            }
        }
        try {
            Bitmap frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false);
            drawBackground(new Canvas(frame), image);
            return frame;
        } finally {
            if (temp != null) temp.recycle();
        }
    }

    static Drawable readWallpaper(Context context) throws ReflectiveOperationException, IOException {
        WallpaperManager wallpaper = WallpaperManager.getInstance(context);
        try (ParcelFileDescriptor file = wallpaper.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)) {
            if (file != null) {
                Bitmap bitmap = decode(ImageDecoder.createSource(() -> asset(file.dup())));
                return new BitmapDrawable(context.getResources(), bitmap);
            }
        }
        if (wallpaper.getWallpaperInfo() == null) return wallpaper.getBuiltInDrawable();

        Class<?> global = Class.forName("android.view.WindowManagerGlobal");
        Object wm = global.getMethod("getWindowManagerService").invoke(null);
        if (wm == null) return null;
        // 由窗口服务读取壁纸本身，供动态壁纸在通知中心使用当前画面。
        Bitmap frame = (Bitmap) Class.forName("android.view.IWindowManager")
                .getMethod("screenshotWallpaper").invoke(wm);
        return frame == null ? null : new BitmapDrawable(context.getResources(), frame);
    }
}
