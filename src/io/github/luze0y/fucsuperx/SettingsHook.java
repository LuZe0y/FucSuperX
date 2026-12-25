package io.github.luze0y.fucsuperx;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * vivo 设置（OriginOS 7）首页顶部注入 FucSuperX 入口。
 *
 * 首页 RecyclerView 适配器 h0 的数据来自 com.vivo.settings.dashboard.a：平铺为
 * List<a$b(obj, layoutRes, hash)>（字段 a）。
 * 1. Hook 适配器 h0.B(List, List)：原版建好列表后在下标 0 插入 a$b(我们的 Tile, R.layout.vivo_dashboard_tile, hash)。
 *    位置 0 时 h0$e.a()/b() 都返回分类类型 p，卡片样式自动为单项圆角卡片，不影响后续条目。
 *    不改 DashboardCategory，m0 分类器与 Tile.equals 不受影响。
 * 2. Hook h0$h.e(Tile, ...)：原版绑定后覆盖图标/摘要/点击（点击打开模块界面）；复用给其他条目时先清理残留摘要。
 *
 * 开关：persist.land.settings_entry  0=不显示入口（默认 1，切换实时增删）
 */
final class SettingsHook {
    static final String PKG = "com.android.settings";
    private static final String TAG = "FucSuperX";
    private static final String TITLE = "FucSuperX";
    private static final String MODULE_PKG = "io.github.luze0y.fucsuperx";
    private static final String MODULE_ACT = "io.github.luze0y.fucsuperx.SettingsActivity";
    private static final int TILE_ID = -0x46535558; // "FSUX"，避开 -7050 / m0.b 等特殊 id
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final View.OnClickListener OPEN_SETTINGS = v -> {
        try {
            Context ctx = v.getContext();
            Intent intent = launchIntent();
            if (!isActivityContext(ctx)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
        } catch (Throwable e) {
            Log.e(TAG, "launch module activity failed", e);
        }
    };

    private final XposedModule module;
    private Class<?> tileCls;
    private Constructor<?> itemCtor;
    private Field fItems, fItemObj, fVList, fItemView;
    private Method mCardStyle;
    private int layoutTile;
    private volatile Object tile; // 当前实例的规范 Tile；重建后通过稳定标识识别旧入口
    private Field fAdapterList;
    private volatile WeakReference<Object> adapterRef; // 首页适配器 h0，用于实时增删入口
    private final Set<View> decorated = Collections.newSetFromMap(new WeakHashMap<>());
    private final Runnable liveToggleTask = this::applyLiveToggle;
    private final Runnable liveLangTask = this::applyLiveLang;

    SettingsHook(XposedModule module) {
        this.module = module;
    }

    void install(ClassLoader cl, ApplicationInfo ai) throws Throwable {
        syncLang();
        SettingsDex.Targets targets = SettingsDex.resolve(module, cl, ai);
        tileCls = targets.tileCls;
        itemCtor = targets.itemCtor;
        fItems = targets.fItems;
        fItemObj = targets.fItemObj;
        fVList = targets.fVList;
        fItemView = targets.fItemView;
        mCardStyle = targets.cardStyle;
        layoutTile = targets.layoutTile;
        fAdapterList = targets.fAdapterList;
        Method setCats = targets.setCats;
        Method bind = targets.bind;

        // a(a$a) 构造很短，会被 ART 内联进 a$a.c()，直接 Hook 不触发。
        // 改为 Hook 适配器 h0.B(List, List)（synchronized，不会被内联）：原版建好列表后再插入入口。
        module.hook(setCats).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object r = chain.proceed();
            Object ad = chain.getThisObject();
            adapterRef = new WeakReference<>(ad);
            try {
                boolean injected;
                synchronized (ad) {
                    Object list = fAdapterList.get(ad);
                    injected = list != null && inject(list);
                }
                if (injected) {
                    Log.i(TAG, "entry injected");
                    call(ad, "x", "FucSuperX entry"); // 再通知一次，确保首帧前刷新
                }
            } catch (Throwable t) {
                Log.e(TAG, "inject failed", t);
            }
            return r;
        });

        module.hook(bind).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object t = chain.getArg(0);
            Object currentTile = tile;
            if (t == null || currentTile == null || t != currentTile) {
                resetIfDecorated(chain.getThisObject());
                return chain.proceed();
            }
            boolean nativeOk = true;
            try {
                chain.proceed();
            } catch (Throwable e) {
                nativeOk = false;
                Log.w(TAG, "native bind failed, using fallback", e);
            }
            try {
                decorate(chain.getThisObject(), nativeOk);
            } catch (Throwable e) {
                Log.e(TAG, "decorate failed", e);
            }
            return null;
        });
        Conf.subscribe(k -> {
            if ("settings_entry".equals(k)) liveToggle();
            else if ("ui_lang".equals(k)) liveLang();
        });
        Log.i(TAG, "settings entry hooks installed");
    }

    private static void syncLang() {
        I18n.setOverride(Conf.get(I18n.PROP_LANG, I18n.LANG_AUTO));
    }

    private static String summary() {
        return I18n.t("模块设置");
    }

    /** 模块界面切换语言后同步设置首页入口摘要。 */
    private void liveLang() {
        syncLang();
        MAIN.removeCallbacks(liveLangTask);
        MAIN.post(liveLangTask);
    }

    private void applyLiveLang() {
        syncLang();
        Object currentTile = tile;
        if (currentTile != null) {
            try {
                set(currentTile, "e", summary());
            } catch (Throwable t) {
                Log.w(TAG, "update tile summary failed", t);
            }
        }
        WeakReference<Object> ref = adapterRef;
        Object ad = ref == null ? null : ref.get();
        if (ad != null) {
            call(ad, "notifyDataSetChanged");
        }
    }

    /** 模块界面切换「设置首页入口」：直接在首页列表里增删入口并刷新，无需重启设置。 */
    private void liveToggle() {
        WeakReference<Object> ref = adapterRef;
        if (ref == null || ref.get() == null) return; // 首页还没创建：下次创建时按新值处理
        MAIN.removeCallbacks(liveToggleTask);
        MAIN.post(liveToggleTask);
    }

    private void applyLiveToggle() {
        WeakReference<Object> ref = adapterRef;
        Object ad = ref == null ? null : ref.get();
        if (ad == null) return;
        try {
            boolean on = !"0".equals(sysProp("persist.land.settings_entry", "1").trim());
            boolean changed;
            synchronized (ad) {
                Object list = fAdapterList.get(ad);
                if (list == null) return;
                changed = on ? inject(list) : remove(list);
            }
            if (changed) {
                call(ad, "notifyDataSetChanged");
                Log.i(TAG, "entry live " + (on ? "shown" : "hidden"));
            }
        } catch (Throwable t) {
            Log.e(TAG, "live toggle failed", t);
        }
    }

    private boolean remove(Object list) throws Throwable {
        @SuppressWarnings("unchecked")
        List<Object> items = (List<Object>) fItems.get(list);
        if (items == null) return false;
        boolean changed = false;
        for (Iterator<Object> it = items.iterator(); it.hasNext(); ) {
            Object item = it.next();
            if (item != null && isEntry(fItemObj.get(item))) {
                it.remove();
                changed = true;
            }
        }
        return changed;
    }

    static Intent launchIntent() {
        return new Intent(Intent.ACTION_MAIN).setComponent(new ComponentName(MODULE_PKG, MODULE_ACT));
    }

    private static boolean isActivityContext(Context ctx) {
        while (ctx instanceof ContextWrapper) {
            if (ctx instanceof Activity) return true;
            ctx = ((ContextWrapper) ctx).getBaseContext();
        }
        return ctx instanceof Activity;
    }

    private Object tile() throws Throwable {
        Object existing = tile;
        if (existing != null) return existing;
        synchronized (this) {
            if (tile != null) return tile;
            Object t = tileCls.getDeclaredConstructor().newInstance();
            set(t, "a", TITLE);
            set(t, "e", summary());
            set(t, "n", TILE_ID);
            set(t, "r", true);
            set(t, "i", launchIntent());
            try {
                Bitmap bm = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
                EntryIcon d = new EntryIcon();
                d.setBounds(0, 0, 96, 96);
                d.draw(new Canvas(bm));
                set(t, "g", Icon.createWithBitmap(bm));
            } catch (Throwable e) {
                Log.w(TAG, "tile icon", e);
            }
            tile = t;
            return t;
        }
    }

    /** 不按标题匹配：主题重建可复制 Tile，必须同时校验类型、专用 id 和目标组件。 */
    private boolean isEntry(Object candidate) throws Throwable {
        if (candidate == null || !tileCls.isInstance(candidate)) return false;
        if (candidate == tile) return true;
        Object id = findField(tileCls, "n").get(candidate);
        Object intent = findField(tileCls, "i").get(candidate);
        return Integer.valueOf(TILE_ID).equals(id) && intent instanceof Intent
                && new ComponentName(MODULE_PKG, MODULE_ACT)
                        .equals(((Intent) intent).getComponent());
    }

    private boolean inject(Object list) throws Throwable {
        if ("0".equals(sysProp("persist.land.settings_entry", "1").trim())) return remove(list);
        @SuppressWarnings("unchecked")
        List<Object> items = (List<Object>) fItems.get(list);
        if (items == null) return false;
        Object t = tile();
        // 已规范化时不修改列表、不触发额外刷新；否则只删除本列表中的模块入口。
        int count = 0;
        boolean canonicalFirst = false;
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            if (item != null && isEntry(fItemObj.get(item))) {
                count++;
                if (i == 0 && fItemObj.get(item) == t) canonicalFirst = true;
            }
        }
        if (count == 1 && canonicalFirst) return false;
        // 先创建，避免构造失败后把已有入口删除。
        Object entry = itemCtor.newInstance(t, layoutTile, Objects.hash(TITLE));
        remove(list);
        items.add(0, entry);
        return true;
    }

    /** 复用曾绑定本入口的 ViewHolder 给原生条目时，先清掉残留摘要与朗读描述。 */
    private void resetIfDecorated(Object holder) {
        try {
            View item = (View) fItemView.get(holder);
            if (item == null || !decorated.remove(item)) return;
            Object vl = fVList.get(holder);
            if (vl != null) {
                call(vl, "setShowSummary", false);
                call(vl, "setSummary", "");
                call(vl, "setContentDescription", (Object) null);
            }
        } catch (Throwable ignored) {
        }
    }

    private void decorate(Object holder, boolean nativeOk) throws Throwable {
        View item = (View) fItemView.get(holder);
        if (item == null) return;
        decorated.add(item);
        Object vl = fVList.get(holder);
        if (vl != null) {
            syncLang();
            String sum = summary();
            if (!nativeOk) {
                call(vl, "setTitle", TITLE);
                if (mCardStyle != null) mCardStyle.invoke(holder, vl, tile);
            }
            call(vl, "setPriorityWidthStates", 1);
            call(vl, "setShowSummary", true);
            call(vl, "setSummary", sum);
            // Resolve the declared application icon through the host package manager so
            // the injected Settings tile uses the same adaptive icon as the launcher.
            EntryIcon icon = new EntryIcon(item.getContext());
            if (!call(vl, "setIcon", icon)) {
                Object iv = call0(vl, "getIconView");
                if (iv instanceof ImageView) ((ImageView) iv).setImageDrawable(icon);
            }
            call(vl, "setContentDescription", TITLE + ", " + sum);
        }
        item.setEnabled(true);
        item.setClickable(true);
        item.setOnClickListener(OPEN_SETTINGS);
    }

    // ---------------- 反射工具 ----------------

    private void set(Object o, String name, Object v) throws Throwable {
        findField(tileCls, name).set(o, v);
    }

    private static <T extends java.lang.reflect.AccessibleObject> T acc(T x) {
        x.setAccessible(true);
        return x;
    }

    private static Field findField(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                return acc(k.getDeclaredField(name));
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static boolean call(Object o, String name, Object... args) {
        try {
            invoke(o, name, args);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, name + " failed: " + t);
            return false;
        }
    }

    private static Object call0(Object o, String name) {
        try {
            return invoke(o, name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object invoke(Object o, String name, Object... args) throws Throwable {
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
                Class<?>[] p = m.getParameterTypes();
                boolean ok = true;
                for (int i = 0; i < p.length && ok; i++) ok = fits(p[i], args[i]);
                if (!ok) continue;
                m.setAccessible(true);
                return m.invoke(o, args);
            }
        }
        throw new NoSuchMethodException(o.getClass().getName() + "." + name);
    }

    private static boolean fits(Class<?> p, Object a) {
        if (a == null) return !p.isPrimitive();
        if (p == int.class) return a instanceof Integer;
        if (p == boolean.class) return a instanceof Boolean;
        if (p == float.class) return a instanceof Float;
        if (p == long.class) return a instanceof Long;
        return p.isInstance(a);
    }

    static String sysProp(String key, String def) {
        return Conf.get(key, def); // LSPosed 远程偏好
    }

    /** 入口图标：优先绘制应用自适应图标，加载失败时保留安全的旧版绘制回退。 */
    static final class EntryIcon extends Drawable {
        private static final Typeface BOLD = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Rect textBounds = new Rect();
        private final Drawable applicationIcon;

        EntryIcon() {
            this(null);
        }

        EntryIcon(Context host) {
            Drawable loaded = null;
            if (host != null) {
                try {
                    loaded = host.getPackageManager().getApplicationIcon(MODULE_PKG);
                } catch (Throwable e) {
                    Log.w(TAG, "application icon unavailable", e);
                }
            }
            applicationIcon = loaded;
            fg.setColor(0xFFFFFFFF);
            fg.setTextAlign(Paint.Align.CENTER);
            fg.setTypeface(BOLD);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            float s = Math.min(b.width(), b.height());
            if (s <= 0f) return;
            float l = b.exactCenterX() - s / 2f, t = b.exactCenterY() - s / 2f;
            bg.setShader(new LinearGradient(l, t, l + s, t + s,
                    0xFF6E8BFF, 0xFF3A4FE0, Shader.TileMode.CLAMP));
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float s = Math.min(b.width(), b.height());
            if (s <= 0f) return;
            float l = b.exactCenterX() - s / 2f, t = b.exactCenterY() - s / 2f;
            if (applicationIcon != null) {
                applicationIcon.setBounds(Math.round(l), Math.round(t), Math.round(l + s), Math.round(t + s));
                applicationIcon.draw(c);
                return;
            }
            rect.set(l, t, l + s, t + s);
            float r = s * 0.3f;
            c.drawRoundRect(rect, r, r, bg);
            fg.setTextSize(s * 0.58f);
            fg.getTextBounds("F", 0, 1, textBounds);
            c.drawText("F", rect.centerX(), rect.centerY() - (textBounds.top + textBounds.bottom) / 2f, fg);
        }

        @Override
        public void setAlpha(int a) {
            bg.setAlpha(a);
            fg.setAlpha(a);
            if (applicationIcon != null) applicationIcon.setAlpha(a);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            if (applicationIcon != null) applicationIcon.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        @Override
        public int getIntrinsicWidth() {
            return 96;
        }

        @Override
        public int getIntrinsicHeight() {
            return 96;
        }
    }
}
