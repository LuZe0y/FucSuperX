package io.github.luze0y.fucsuperx;

import android.content.res.Configuration;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.icu.util.Calendar;
import android.icu.util.ChineseCalendar;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * 通知中心顶部时间 / 日期改成 iOS 式大号居中，可选显示农历和通知卡材质字形。
 * 日期居中放在上面一行（右侧按钮保持在这一行），时间放大后居中放在下面。
 * 只作用于通知中心（父级为 VivoSimpleHeaderContainer 的 VivoQSHeader），控制中心不动；横屏不动。
 *   nc_bigclock      1 开（默认）/ 0 关
 *   nc_clock_scale   时间字号倍数 1~3，默认 2
 *   nc_land_split    横屏分栏时，时间日期在所在半屏垂直居中（与 NcLand 共用开关，左右由 nc_land_side 决定）
 *   nc_clock_font    sys=系统默认 | lock=跟随锁屏（时间、日期都取锁屏当前字体）| /system/fonts 下的字体文件名
 *   nc_clock_wght    自选字体的字重 100~900，-1 = 字体默认
 *   nc_clock_offset  时间 / 日期整体下移距离 0~200dp，默认 42（约为原顶部距离的一倍）
 *   nc_top_blur      1 开（默认）/ 0 关：上滑通知时顶部渐进模糊延长到时间下方（竖屏），见 NcTopBlur
 *   nc_top_blur_ext  模糊在时间数字下沿以下再延伸的距离 0~200dp，默认 40
 *   nc_date_oneline  1 开（默认）/ 0 关：日期与星期显示在同一行
 * 时间放大后超出可用宽度（如开启显秒）时自动缩小到正好一行，不会被换行。
 */
final class NcHeader {
    private static final String TAG = "FucSuperX";
    private static final String HEADER = "com.vivo.systemuiplugin.systemui.statusbar.header.VivoQSHeader";
    private static final String CONTAINER = "com.vivo.systemuiplugin.systemui.VivoSimpleHeaderContainer";
    private static final String PKG = "com.vivo.systemuiplugin";
    private static final String DATE_VIEW = "com.vivo.systemuiplugin.systemui.statusbar.header.VivoDateView";

    private final XposedModule module;
    private final ClassLoader systemUiLoader;
    private volatile boolean on = true;
    private volatile float scale = 2f;
    private volatile float offsetDp = 42f;
    private volatile boolean landSplit = true;
    private volatile String font = "sys";
    private volatile int wght = -1;
    private volatile boolean topBlur = true;
    private volatile float blurExtDp = 40f;
    private volatile boolean dateOneLine = true;
    private volatile boolean lunarDate;
    private final NcTextGlass textGlass;
    private final Map<View, Integer> availW = new WeakHashMap<>();        // header -> 时间可用宽度
    record DateText(CharSequence original, String rendered) {
        static String lunar(int month, int day, boolean leap) {
            if (I18n.lang() == I18n.EN) {
                return leap ? I18n.f("农历闰%d月%d日", month, day) : I18n.f("农历%d月%d日", month, day);
            }
            String[] months = {"正", "二", "三", "四", "五", "六", "七", "八", "九", "十", "冬", "腊"};
            String digits = "一二三四五六七八九";
            String date = switch (day) {
                case 10 -> "初十";
                case 20 -> "二十";
                case 30 -> "三十";
                default -> (day < 10 ? "初" : day < 20 ? "十" : "廿") + digits.charAt(day % 10 - 1);
            };
            return "农历" + (leap ? "闰" : "") + months[month - 1] + "月" + date;
        }

        static DateText render(DateText previous, CharSequence current, boolean single, String lunar) {
            CharSequence original = previous != null && previous.rendered.contentEquals(current)
                    ? previous.original : current;
            String text = original.toString();
            if (single) text = text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
                    .replace('\u0085', ' ').replace('\u2028', ' ').replace('\u2029', ' ');
            if (!lunar.isEmpty()) text += " · " + lunar;
            return new DateText(original, text);
        }
    }
    private final Map<TextView, DateText> dates = new WeakHashMap<>();
    private record DateBounds(int lines, int pixels, TextUtils.TruncateAt ellipsis) {}
    private final Map<TextView, DateBounds> dateBounds = new WeakHashMap<>();
    private Field fTopBlur;
    private final Map<View, Integer> blurWant = new WeakHashMap<>(); // top_blur_view -> 延长后的高度
    private int idHour, idLockDate;
    private boolean lockMissLogged;
    private final Map<TextView, Object[]> faces = new WeakHashMap<>(); // {系统字体, 系统可变轴, 上次写入字体, 上次写入轴}
    private final Map<String, Typeface> fileFaces = new HashMap<>();
    private final Map<TextView, Object[]> metrics = new WeakHashMap<>(); // {includeFontPadding, fallbackLineSpacing, extra, mult}
    /** 紧凑模式下时间数字的可见下沿（相对时间控件顶部），供横屏清除按钮定位。 */
    static final Map<View, Integer> VISUAL_BOTTOM = new WeakHashMap<>();
    private Class<?> headerClass;
    private Field fClock, fDate, fIcons;
    private Method mSetMeasured;
    private int idDate, idIcons;
    private final Map<View, Boolean> headers = new WeakHashMap<>();      // header -> 是否通知中心（null = 未判定）
    private final Map<View, Float> headerAlphas = new WeakHashMap<>();   // header -> 虚拟淡入淡出透明度（保持宿主 View.alpha=1）
    private boolean bypassHeaderAlpha;
    private final Map<TextView, float[]> sizes = new WeakHashMap<>();    // 时间 -> {系统字号, 上次写入}
    private final Map<TextView, Integer> gravity = new WeakHashMap<>();  // 日期 -> 原 gravity
    private final Handler main = new Handler(Looper.getMainLooper());

    NcHeader(XposedModule module, ClassLoader systemUiLoader) {
        this.module = module;
        this.systemUiLoader = systemUiLoader;
        textGlass = new NcTextGlass(module, systemUiLoader);
    }

    void install(ClassLoader cl) throws Throwable {
        load();
        Conf.subscribe(k -> {
            if (k != null && (k.startsWith("nc_") || ("ui_lang".equals(k) && lunarDate))) {
                main.post(() -> {
                    boolean materialOnly = k.startsWith("nc_text_glass_");
                    if (materialOnly) textGlass.load();
                    else load();
                    refreshAll(materialOnly);
                });
            }
        });
        headerClass = cl.loadClass(HEADER);
        fDate = optionalHeaderField("mRightDateView");
        fIcons = optionalHeaderField("mIconContainer");
        installDateHook(cl);
        fClock = headerClass.getDeclaredField("mHeaderClock");
        fClock.setAccessible(true);
        mSetMeasured = View.class.getDeclaredMethod("setMeasuredDimension", int.class, int.class);
        mSetMeasured.setAccessible(true);

        Method ucr = headerClass.getDeclaredMethod("updateClockResource", boolean.class);
        module.hook(ucr).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object r = chain.proceed();
            View h = (View) chain.getThisObject();
            track(h);
            applyStyle(h);
            return r;
        });
        Method att = headerClass.getDeclaredMethod("onAttachedToWindow");
        module.hook(att).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object r = chain.proceed();
            View h = (View) chain.getThisObject();
            // The header can be reattached after its ancestors have changed.
            synchronized (headers) { headers.put(h, null); }
            applyStyle(h);
            h.requestLayout();
            return r;
        });
        // 旋转屏幕时系统不一定重设时间字号：这里按当前方向重算（横屏恢复系统字号），否则放大的字会被裁掉
        Method occ = headerClass.getDeclaredMethod("onConfigurationChanged", Configuration.class);
        module.hook(occ).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object r = chain.proceed();
            View h = (View) chain.getThisObject();
            track(h);
            applyStyle(h);
            h.requestLayout();
            return r;
        });
        installClockTransitionHooks(cl);
        // 使用原生飞行动画时，在测量过渡时钟之前同步字体与行高。
        Method gvw = headerClass.getDeclaredMethod("getViewWidth", View.class);
        module.hook(gvw).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object a = chain.getArg(0);
            View h = (View) chain.getThisObject();
            TextView c = clock(h);
            if (a instanceof TextView && a != c && c != null && !useShortTransition(h)) {
                syncFake((TextView) a, c, h);
            }
            return chain.proceed();
        });
        // VivoQSHeader 没有覆写 onMeasure，挂在父类 ConstraintLayout 上并按实例过滤
        Method om = headerClass.getSuperclass().getDeclaredMethod("onMeasure", int.class, int.class);
        module.hook(om).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object self = chain.getThisObject();
            if (!headerClass.isInstance(self)) return chain.proceed();
            View h = (View) self;
            // 在 ConstraintLayout 计算 wrap_content 前合并，原生小号时钟也走同一日期逻辑。
            TextView date = dateView(h);
            if (date != null) checkDateBeforeMeasure(h, date);
            Object r = chain.proceed();
            if (active(h)) remeasure(h, (Integer) chain.getArg(0));
            return r;
        });
        Method ol = headerClass.getDeclaredMethod("onLayout", boolean.class, int.class, int.class, int.class, int.class);
        module.hook(ol).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object r = chain.proceed();
            View h = (View) chain.getThisObject();
            if (active(h)) {
                relayout(h);
                if ("lock".equals(font)) h.post(() -> applyStyle(h)); // 锁屏换字体后跟上（无变化时不做任何事）
            } else topBlur(h, null, null);
            if (textGlass.enabled()) applyTextGlass(h);
            return r;
        });
        try {
            Method glassChanged = headerClass.getDeclaredMethod("onGlassMaterialLevelChanged");
            module.hook(glassChanged).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                if (textGlass.enabled()) applyTextGlass((View) chain.getThisObject());
                return result;
            });
        } catch (NoSuchMethodException ignored) {
        }
        // top_blur_view 在 RelativeLayout 里（第一个子视图，先于顶栏布局）；父级单独重新布局时会按测量高度复位
        Method rl = android.widget.RelativeLayout.class.getDeclaredMethod("onLayout",
                boolean.class, int.class, int.class, int.class, int.class);
        module.hook(rl).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object r = chain.proceed();
            Object self = chain.getThisObject();
            View match = null;
            List<View> more = null;
            synchronized (blurWant) {
                if (!blurWant.isEmpty()) {
                    for (View b : blurWant.keySet()) {
                        if (b != null && b.getParent() == self) {
                            if (match == null) match = b;
                            else {
                                if (more == null) more = new ArrayList<>(2);
                                more.add(b);
                            }
                        }
                    }
                }
            }
            if (match != null) stretch(match);
            if (more != null) for (View b : more) stretch(b);
            return r;
        });
        Log.i(TAG, "nc header hooks installed, on=" + on + " scale=" + scale);
    }

    // 日期变化、语言、时区和分屏配置都会触发系统重写原文。此钩子独立于大号时钟的安装。
    private void installDateHook(ClassLoader cl) {
        try {
            Class<?> dv = cl.loadClass(DATE_VIEW);
            Method updateDate = dv.getDeclaredMethod("updateDate");
            module.hook(updateDate).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                TextView t = (TextView) chain.getThisObject();
                Object r = chain.proceed();
                ViewParent p = t.getParent();
                while (p != null && !headerClass.isInstance(p)) p = p.getParent();
                if (p instanceof View && headerClass.isInstance(p)) {
                    updateDateText((View) p, t);
                }
                return r;
            });
        } catch (Throwable t) {
            Log.w(TAG, "nc header: date view hook failed: " + t);
        }
    }

    private boolean useShortTransition(View header) {
        return textGlass.enabled() && isNc(header);
    }

    private void installClockTransitionHooks(ClassLoader pluginLoader) {
        try {
            Method shortAnimation = headerClass.getDeclaredMethod("runShortAnimation");
            Class<?> controller = Class.forName(
                    "com.vivo.systemui.animation.header.VivoQsHeaderTransitionAnimationController",
                    false, systemUiLoader);
            Method enableAnimation = controller.getDeclaredMethod("enableAnimation");
            // 插件顶栏走系统的原位淡入淡出，SystemUI 同时停用负责另一半过渡的假时钟。
            module.hook(shortAnimation).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain ->
                    useShortTransition((View) chain.getThisObject()) ? true : chain.proceed());
            module.hook(enableAnimation).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain ->
                    textGlass.enabled() ? false : chain.proceed());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "nc header: clock transition hooks unavailable", e);
        }
        try {
            Method appear = headerClass.getDeclaredMethod("runAppearScaleAnimate");
            module.hook(appear).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                View header = (View) chain.getThisObject();
                boolean activeGlass = useShortTransition(header);
                if (activeGlass) textGlass.onHeaderAppear(clock(header));
                Object result = chain.proceed();
                // runAppearScaleAnimate 在启动 mLandAlphaAnimator 前会调 resetViewState，
                // 把非玻璃子控件复位回当前虚拟透明度，避免首帧闪一下。
                if (activeGlass) reapplyVirtualHeaderAlpha(header);
                return result;
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "nc header: clock appear hook unavailable", e);
        }
        try {
            Method setAlpha = headerClass.getDeclaredMethod("setAlpha", float.class);
            Method getLandAlpha = headerClass.getDeclaredMethod("getLandHeaderAnimAlpha");
            // 宿主 VivoQSHeader.alpha < 1 会触发 HWUI saveLayerAlpha，使 GLYPH_EFFECT=4 退化到
            // BackdropBlurDrawable 无 SDF 路径（整个 300ms 淡入期缺失边缘高光与折射，结束瞬间跳变）。
            // 保持宿主及文字玻璃控件真实 View.alpha=1，由着色器 uReveal 与非玻璃子控件同步完成淡入淡出。
            module.hook(setAlpha).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                View header = (View) chain.getThisObject();
                if (bypassHeaderAlpha || !useShortTransition(header)) return chain.proceed();
                float alpha = clampAlpha((Float) chain.getArg(0));
                headerAlphas.put(header, alpha);
                Object result = null;
                if (alpha >= 1f || Float.compare(header.getAlpha(), 1f) != 0) {
                    result = chain.proceed(new Object[]{1f});
                }
                applyVirtualHeaderAlpha(header, alpha);
                return result;
            });
            module.hook(getLandAlpha).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                View header = (View) chain.getThisObject();
                if (useShortTransition(header)) {
                    Float saved = headerAlphas.get(header);
                    if (saved != null) return saved;
                }
                return chain.proceed();
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "nc header: virtual alpha hooks unavailable", e);
        }
        try {
            Class<?> spring = pluginLoader.loadClass("com.vivo.systemuiplugin.systemui.qs.anim.QSGridSpringDisplayableKt");
            Method scaleView = spring.getDeclaredMethod("applySoftEffectScale", View.class, float.class);
            module.hook(scaleView).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                View view = (View) chain.getArg(0);
                if ((Float) chain.getArg(1) != 0f && textGlass.hasGlass(view)) {
                    return chain.proceed(new Object[]{view, 0f});
                }
                return chain.proceed();
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "nc header: clock spring hook unavailable", e);
        }
    }

    private void track(View h) {
        synchronized (headers) {
            if (!headers.containsKey(h)) headers.put(h, null);
        }
    }

    private boolean isNc(View h) {
        Boolean c;
        synchronized (headers) {
            c = headers.get(h);
        }
        if (c != null) return c;
        ViewParent p = h.getParent();
        if (p == null) return false; // 尚未挂到父级，下次再判定
        boolean nc = false;
        for (int i = 0; i < 6 && p != null; i++, p = p.getParent()) {
            if (CONTAINER.equals(p.getClass().getName())) {
                nc = true;
                break;
            }
        }
        synchronized (headers) {
            headers.put(h, nc);
        }
        Log.i(TAG, "nc header " + Integer.toHexString(System.identityHashCode(h)) + " notification=" + nc);
        return nc;
    }

    private boolean active(View h) {
        boolean portrait = h.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
        return on && (portrait || landSplit) && isNc(h);
    }

    private TextView clock(View h) {
        try {
            Object c = fClock.get(h);
            return c instanceof TextView ? (TextView) c : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private Field optionalHeaderField(String name) {
        try {
            Field field = headerClass.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException | SecurityException ignored) {
            return null;
        }
    }

    // 插件重新打包后资源号会变化。优先用系统自己绑定的视图，字段尚未初始化时按资源名查找。
    private View headerChild(View h, Field field, String name, boolean date) {
        if (field != null) {
            try {
                if (field.get(h) instanceof View child) return child;
            } catch (IllegalAccessException ignored) {}
        }
        int id = date ? idDate : idIcons;
        if (id == 0) {
            id = h.getResources().getIdentifier(name, "id", PKG);
            if (date) idDate = id;
            else idIcons = id;
        }
        return id == 0 ? null : h.findViewById(id);
    }

    private TextView dateView(View h) {
        View date = headerChild(h, fDate, "right_date", true);
        if (date instanceof TextView t) return t;
        if (h instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child instanceof TextView t && DATE_VIEW.equals(t.getClass().getName())) return t;
            }
        }
        return null;
    }

    /** 时间字号 = 系统字号 × 倍数；日期文字居中。关闭或不适用时恢复系统值。 */
    private void applyStyle(View h) {
        boolean act = active(h);
        TextView c = clock(h);
        String f = font;
        if (c != null) {
            if (!act || "sys".equals(f)) applyFont(c, null, null);
            else if ("lock".equals(f)) {
                TextView lh = lockView(h, "hour", true);
                if (lh != null) applyFont(c, lh.getTypeface(), lh.getFontVariationSettings());
            } else applyFont(c, fileFace(f), null);
            sizeClock(h, c, act);
            compact(c, act && !"sys".equals(f));
            syncBar(h, c, act && !textGlass.enabled() && !"sys".equals(f) && metrics.containsKey(c));
        }
        TextView d = dateView(h);
        if (d != null) {
            if (act && "lock".equals(f)) {
                TextView ld = lockView(h, "date", false);
                if (ld != null) applyFont(d, ld.getTypeface(), ld.getFontVariationSettings());
            } else applyFont(d, null, null);
            updateDateText(h, d);
            if (!gravity.containsKey(d)) gravity.put(d, d.getGravity());
            int g = act ? Gravity.CENTER_HORIZONTAL : gravity.get(d);
            if (d.getGravity() != g) d.setGravity(g);
        }
        if (isNc(h)) {
            textGlass.apply(c, d);
            syncVirtualHeaderAlpha(h);
        }
    }

    private void applyTextGlass(View h) {
        if (!isNc(h)) return;
        textGlass.apply(clock(h), dateView(h));
        syncVirtualHeaderAlpha(h);
    }

    private static float clampAlpha(float alpha) {
        return Float.isNaN(alpha) ? 1f : Math.max(0f, Math.min(1f, alpha));
    }

    private void setRawHeaderAlpha(View header, float alpha) {
        bypassHeaderAlpha = true;
        try {
            header.setAlpha(alpha);
        } finally {
            bypassHeaderAlpha = false;
        }
    }

    private void syncVirtualHeaderAlpha(View header) {
        if (useShortTransition(header)) {
            Float saved = headerAlphas.get(header);
            if (saved == null) {
                saved = clampAlpha(header.getAlpha());
                headerAlphas.put(header, saved);
                if (Float.compare(header.getAlpha(), 1f) != 0) setRawHeaderAlpha(header, 1f);
            }
            applyVirtualHeaderAlpha(header, saved);
        } else {
            Float saved = headerAlphas.remove(header);
            if (saved != null) {
                if (header instanceof ViewGroup group) {
                    for (int i = 0; i < group.getChildCount(); i++) {
                        View v = group.getChildAt(i);
                        if (Float.compare(v.getAlpha(), 1f) != 0) v.setAlpha(1f);
                    }
                }
                setRawHeaderAlpha(header, saved);
            }
        }
    }

    private void reapplyVirtualHeaderAlpha(View header) {
        Float saved = headerAlphas.get(header);
        if (saved != null) applyVirtualHeaderAlpha(header, saved);
    }

    private void applyVirtualHeaderAlpha(View header, float alpha) {
        textGlass.setHeaderAlpha(alpha);
        if (header instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View v = group.getChildAt(i);
                float want = textGlass.hasGlass(v) ? 1f : alpha;
                if (Float.compare(v.getAlpha(), want) != 0) v.setAlpha(want);
            }
        }
    }

    /**
     * 时间字号 = 系统字号 × 倍数；超出可用宽度时（显秒、字号倍数大、宽字体）按最宽数字估算缩小到正好一行，
     * 秒数跳动时宽度不会来回变。不适用时恢复系统字号。
     */
    private void sizeClock(View h, TextView c, boolean act) {
        float now = c.getTextSize();
        float[] st = sizes.get(c);
        float base = st != null && Float.compare(now, st[1]) == 0 ? st[0] : now;
        float want = act ? base * scale : base;
        Integer aw;
        synchronized (availW) {
            aw = availW.get(h);
        }
        if (act && aw != null && aw > 0) {
            float tw = templateWidth(c, want);
            if (tw > aw) want = (float) Math.floor(want * aw / tw);
        }
        if (st == null) sizes.put(c, st = new float[2]);
        st[0] = base;
        st[1] = want;
        if (Float.compare(want, now) != 0) c.setTextSize(TypedValue.COMPLEX_UNIT_PX, want);
    }

    /** 按 size 排版时文字的宽度，所有数字按最宽的那个计算（不随时间变化）。 */
    private static float templateWidth(TextView c, float size) {
        CharSequence cs = c.getText();
        if (cs == null || cs.length() == 0) return 0;
        android.text.TextPaint p = new android.text.TextPaint(c.getPaint());
        p.setTextSize(size);
        char wide = '0';
        float ww = -1;
        for (char ch = '0'; ch <= '9'; ch++) {
            float w = p.measureText(String.valueOf(ch));
            if (w > ww) {
                ww = w;
                wide = ch;
            }
        }
        StringBuilder sb = new StringBuilder(cs.length());
        for (int i = 0; i < cs.length(); i++) {
            char ch = cs.charAt(i);
            sb.append(ch >= '0' && ch <= '9' ? wide : ch);
        }
        return p.measureText(sb.toString()) + c.getPaddingLeft() + c.getPaddingRight() + 1;
    }

    // Preserve the original limit mode (lines vs pixels) and restore it on exit.
    private void constrainDate(TextView t, boolean single) {
        if (single) {
            if (!dateBounds.containsKey(t)) {
                dateBounds.put(t, new DateBounds(t.getMaxLines(), t.getMaxHeight(), t.getEllipsize()));
            }
            if (t.getMaxLines() != 1) t.setMaxLines(1);
            if (t.getEllipsize() != TextUtils.TruncateAt.END) t.setEllipsize(TextUtils.TruncateAt.END);
        } else {
            DateBounds old = dateBounds.remove(t);
            if (old == null) return;
            if (t.getMaxLines() == 1) {
                if (old.lines() >= 0) t.setMaxLines(old.lines());
                else if (old.pixels() >= 0) t.setMaxHeight(old.pixels());
            }
            if (t.getEllipsize() == TextUtils.TruncateAt.END) t.setEllipsize(old.ellipsis());
        }
    }

    private void checkDateBeforeMeasure(View h, TextView t) {
        boolean nc = isNc(h);
        boolean single = nc && dateOneLine && portrait(h);
        DateText saved = dates.get(t);
        if (!single && !(nc && lunarDate) && saved == null && !dateBounds.containsKey(t)) return;
        if (single != dateBounds.containsKey(t) || saved == null
                || !TextUtils.equals(t.getText(), saved.rendered()) || !nc) {
            updateDateText(h, t);
        } else if (single) {
            constrainDate(t, true);
        }
    }

    private void updateDateText(View h, TextView t) {
        boolean nc = isNc(h);
        if (!nc && !dateBounds.containsKey(t) && !dates.containsKey(t)) return;
        boolean single = nc && dateOneLine && portrait(h);
        constrainDate(t, single);
        CharSequence current = t.getText();
        if (TextUtils.isEmpty(current)) {
            dates.remove(t);
            return;
        }
        boolean lunar = nc && lunarDate;
        DateText next = DateText.render(dates.get(t), current, single, lunar ? lunarToday() : "");
        if (!single && !lunar) {
            dates.remove(t);
            if (!TextUtils.equals(current, next.original())) t.setText(next.original());
        } else {
            dates.put(t, next);
            if (!TextUtils.equals(current, next.rendered())) t.setText(next.rendered());
        }
    }

    private static String lunarToday() {
        ChineseCalendar lunar = new ChineseCalendar();
        return DateText.lunar(lunar.get(Calendar.MONTH) + 1, lunar.get(Calendar.DAY_OF_MONTH),
                lunar.get(Calendar.IS_LEAP_MONTH) == 1);
    }

    /** tf 为 null 时恢复系统字体；系统自己改过字体（与上次写入不同）时以系统新值为准。 */
    private void applyFont(TextView t, Typeface tf, String var) {
        Typeface cur = t.getTypeface();
        String curVar = t.getFontVariationSettings();
        Object[] st = faces.get(t);
        if (st == null || !Objects.equals(cur, st[2]) || !Objects.equals(curVar, st[3])) {
            st = new Object[]{cur, curVar, cur, curVar};
            faces.put(t, st);
        }
        Typeface wantTf = tf == null ? (Typeface) st[0] : tf;
        String wantVar = tf == null ? (String) st[1] : var;
        if (!Objects.equals(cur, wantTf)) t.setTypeface(wantTf);
        if (!Objects.equals(t.getFontVariationSettings(), wantVar)) {
            try {
                t.setFontVariationSettings(wantVar);
            } catch (Throwable ignored) {
            }
        }
        st[2] = t.getTypeface();
        st[3] = t.getFontVariationSettings();
    }

    private Method depGet, sbGet;
    private Class<?> transferIf;
    private boolean sbMissLogged;

    /** 状态栏真时钟（SystemUI 通过 IPluginInOutAnimateTransfer 提供给插件）。 */
    private TextView barClock(View h) {
        try {
            if (sbGet == null) {
                ClassLoader cl = h.getClass().getClassLoader();
                Class<?> dep = Class.forName("com.android.systemui.plugins.PluginDependency", false, cl);
                transferIf = Class.forName("com.android.systemui.plugins.vivo.IPluginInOutAnimateTransfer", false, cl);
                Method g = dep.getDeclaredMethod("get", Class.class);
                g.setAccessible(true);
                depGet = g;
                sbGet = transferIf.getMethod("getStatusBarClockView");
            }
            Object o = depGet.invoke(null, transferIf);
            Object v = o == null ? null : sbGet.invoke(o);
            if (v instanceof TextView) return (TextView) v;
        } catch (Throwable t) {
            if (!sbMissLogged) Log.w(TAG, "nc header: status bar clock: " + t);
            sbMissLogged = true;
            return null;
        }
        if (!sbMissLogged) Log.i(TAG, "nc header: status bar clock not a TextView");
        sbMissLogged = true;
        return null;
    }

    /** 状态栏时钟跟顶栏时间用同一种字体；选回系统默认时还原。 */
    private void syncBar(View h, TextView c, boolean custom) {
        TextView sb = barClock(h);
        if (sb == null) return;
        if (custom) {
            if (!barShift.containsKey(sb)) {
                float base = glyphCenter(sb);
                if (Float.isNaN(base)) return; // 还没排版，下次再来
                barShift.put(sb, new float[]{sb.getPaddingTop(), sb.getPaddingBottom(), sb.getTop() + base});
                if (barHooked.put(sb, Boolean.TRUE) == null) {
                    // 换字体后控件高度会变、父布局会重新居中它，要等布局完成再对齐
                    sb.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> v.post(() -> alignBar((TextView) v)));
                }
            }
            applyFont(sb, c.getTypeface(), c.getFontVariationSettings());
            compact(sb, false);
            sb.post(() -> alignBar(sb));
        } else {
            applyFont(sb, null, null);
            compact(sb, false);
            float[] st = barShift.remove(sb);
            if (st != null) sb.setPadding(sb.getPaddingLeft(), (int) st[0], sb.getPaddingRight(), (int) st[1]);
        }
    }

    /** {原 paddingTop, 原 paddingBottom, 系统字体下数字中心（父布局坐标，原 padding）} */
    private final Map<TextView, float[]> barShift = new WeakHashMap<>();
    private final Map<TextView, Boolean> barHooked = new WeakHashMap<>();

    /** 换字体后数字中心会上下偏（HA 系列偏高），用上下 padding 等量反向挪回，控件总高度不变。 */
    private void alignBar(TextView sb) {
        float[] st = barShift.get(sb);
        if (st == null) return;
        float now = glyphCenter(sb);
        if (Float.isNaN(now)) return;
        now += sb.getTop(); // 与记录的原位置一样按父布局坐标比较
        int curShift = sb.getPaddingTop() - (int) st[0];
        int d = Math.round(st[2] - (now - curShift));
        if (d == curShift) return;
        Log.i(TAG, "nc header: status bar clock re-center " + curShift + " -> " + d);
        sb.setPadding(sb.getPaddingLeft(), (int) st[0] + d, sb.getPaddingRight(), (int) st[1] - d);
    }

    /** 数字（0~9 和冒号）可见部分的垂直中心，相对控件顶部，含 gravity 偏移。 */
    private static float glyphCenter(TextView t) {
        android.text.Layout l = t.getLayout();
        if (l == null || t.getHeight() == 0) return Float.NaN;
        Rect b = new Rect();
        t.getPaint().getTextBounds("0123456789:", 0, 11, b);
        if (b.height() <= 0) return Float.NaN;
        return t.getTotalPaddingTop() + l.getLineBaseline(0) + (b.top + b.bottom) / 2f;
    }

    private static float glyphCenterOnScreen(TextView t) {
        float c = glyphCenter(t);
        if (Float.isNaN(c)) return c;
        int[] o = new int[2];
        t.getLocationOnScreen(o);
        return o[1] + c * t.getScaleY();
    }

    private void syncFake(TextView fake, TextView c, View h) {
        boolean custom = active(h) && !"sys".equals(font) && metrics.containsKey(c);
        if (custom) applyFont(fake, c.getTypeface(), c.getFontVariationSettings());
        else applyFont(fake, null, null);
        compact(fake, custom);
        syncBar(h, c, custom);
        fake.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        fake.layout(fake.getLeft(), fake.getTop(), fake.getLeft() + fake.getMeasuredWidth(),
                fake.getTop() + fake.getMeasuredHeight());
    }

    /**
     * 紧凑模式（自选字体）下数字的可见上下沿，相对时间控件顶部；系统字体或未排版时返回 null。
     * 用「0123456789:」的边界，分钟变化时高度不跳动。
     */
    private int[] glyphs(TextView t) {
        if (!metrics.containsKey(t) || t.getLayout() == null) return null;
        Rect b = new Rect();
        String s = "0123456789:";
        t.getPaint().getTextBounds(s, 0, s.length(), b);
        if (b.height() <= 0) return null;
        int base = t.getPaddingTop() + t.getLayout().getLineBaseline(0);
        return new int[]{base + b.top, base + b.bottom};
    }

    private static int gap(View h) {
        return Math.round(6 * h.getResources().getDisplayMetrics().density);
    }

    /**
     * HA 系列（锁屏时钟用的也是）字体的行高远大于数字本身，换上后时间一行会变得很高。
     * 自选字体时去掉字体内边距和备用字体行距，行高固定为字号的 1.12 倍；恢复系统字体时还原。
     */
    private void compact(TextView t, boolean on) {
        Object[] m = metrics.get(t);
        if (!on) {
            if (m == null) return;
            metrics.remove(t);
            t.setIncludeFontPadding((Boolean) m[0]);
            t.setFallbackLineSpacing((Boolean) m[1]);
            t.setLineSpacing((Float) m[2], (Float) m[3]);
            return;
        }
        if (m == null) {
            metrics.put(t, new Object[]{t.getIncludeFontPadding(), t.isFallbackLineSpacing(),
                    t.getLineSpacingExtra(), t.getLineSpacingMultiplier()});
        }
        if (t.getIncludeFontPadding()) t.setIncludeFontPadding(false);
        if (t.isFallbackLineSpacing()) t.setFallbackLineSpacing(false);
        int lh = Math.round(t.getTextSize() * 1.12f);
        if (t.getLineHeight() != lh) t.setLineHeight(lh);
    }

    /** 锁屏时钟（插件 hour / date），与通知中心在同一窗口内。 */
    private TextView lockView(View h, String name, boolean hour) {
        int id = hour ? idHour : idLockDate;
        if (id == 0) {
            id = h.getResources().getIdentifier(name, "id", PKG);
            if (hour) idHour = id;
            else idLockDate = id;
        }
        View v = id == 0 ? null : h.getRootView().findViewById(id);
        if (!(v instanceof TextView)) {
            if (!lockMissLogged) {
                lockMissLogged = true;
                Log.i(TAG, "nc header: lockscreen " + name + " view not found");
            }
            return null;
        }
        return (TextView) v;
    }

    private Typeface fileFace(String name) {
        if (!name.matches("[A-Za-z0-9_.-]+")) return null;
        String key = name + "@" + wght;
        synchronized (fileFaces) {
            if (fileFaces.containsKey(key)) return fileFaces.get(key);
        }
        Typeface tf = null;
        File f = new File("/system/fonts/" + (name.endsWith(".ttf") ? name : name + ".ttf"));
        if (f.isFile()) {
            try {
                Typeface.Builder b = new Typeface.Builder(f);
                if (wght > 0) b.setFontVariationSettings("'wght' " + wght);
                tf = b.build();
            } catch (Throwable t) {
                Log.w(TAG, "nc header font load failed: " + f, t);
            }
        }
        synchronized (fileFaces) {
            fileFaces.put(key, tf);
        }
        return tf;
    }

    /** 高度改为「日期一行 + 大号时间」。 */
    private void remeasure(View h, int wSpec) {
        View c = clock(h), d = dateView(h);
        if (c == null || d == null) return;
        int w = View.MeasureSpec.getSize(wSpec);
        if (w <= 0) w = h.getMeasuredWidth();
        int avail = Math.max(0, w - h.getPaddingLeft() - h.getPaddingRight());
        int at = View.MeasureSpec.makeMeasureSpec(avail, View.MeasureSpec.AT_MOST);
        int un = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        synchronized (availW) {
            availW.put(h, avail);
        }
        sizeClock(h, (TextView) c, true); // 文字（如显秒）或宽度变了时重新适配，未变时不做任何事
        compact((TextView) c, metrics.containsKey(c)); // 字号变了行高跟着变
        c.measure(at, un);
        d.measure(at, un);
        int[] g = glyphs((TextView) c);
        int content = d.getMeasuredHeight() + (g == null ? c.getMeasuredHeight() : gap(h) + g[1] - g[0] + gap(h));
        int need = h.getPaddingTop() + topOffset(h, content) + content + h.getPaddingBottom();
        if (need <= h.getMeasuredHeight()) return;
        try {
            mSetMeasured.invoke(h, h.getMeasuredWidthAndState(), need);
        } catch (Throwable t) {
            Log.w(TAG, "nc header measure failed", t);
        }
    }

    /** 日期居中在上，时间居中在下，右侧按钮与日期同一行。 */
    private void relayout(View h) {
        View c = clock(h), d = dateView(h), ic = headerChild(h, fIcons, "icon_container", false);
        if (c == null || d == null) return;
        int dw = d.getMeasuredWidth(), dh = d.getMeasuredHeight();
        int cw = c.getMeasuredWidth(), ch = c.getMeasuredHeight();
        int[] g = glyphs((TextView) c);
        int vis = g == null ? ch : gap(h) + g[1] - g[0] + gap(h); // 时间实际占用的高度
        int W = h.getWidth(), top = h.getPaddingTop() + topOffset(h, dh + vis);
        int dx = (W - dw) / 2;
        d.layout(dx, top, dx + dw, top + dh);
        int cx = (W - cw) / 2, cy = top + dh;
        if (g != null) cy += gap(h) - g[0]; // 让数字可见部分紧贴日期下方，控件上方的空白与日期重叠（日期在上层，点按不受影响）
        c.layout(cx, cy, cx + cw, cy + ch);
        synchronized (VISUAL_BOTTOM) {
            if (g != null) VISUAL_BOTTOM.put(c, g[1]);
            else VISUAL_BOTTOM.remove(c);
        }
        if (ic != null && ic.getVisibility() != View.GONE) {
            int iw = ic.getWidth(), ih = ic.getHeight(), il, it;
            if (h.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT) {
                il = ic.getLeft(); // 竖屏：与日期同一行，横向位置不变
                it = top + Math.max(0, (dh - ih) / 2);
            } else {
                il = -firstVisibleLeft(ic); // 横屏：左半屏左上角（状态栏下方）
                it = landIconTop(h);
            }
            ic.layout(il, it, il + iw, it + ih);
        }
        topBlur(h, c, g);
        h.setPivotX(cx + cw / 2f); // 系统展开动画以时间为中心缩放
        h.setPivotY(g == null ? cy + ch / 2f : cy + (g[0] + g[1]) / 2f);
    }

    /**
     * 上滑通知时系统在顶栏显示一段渐进模糊（top_blur_view，固定 120 / 160dp），大号时间的下半截在模糊外，
     * 通知滑上去会和时间叠在一起。竖屏大号居中时把它拉长到时间数字下沿再往下 nc_top_blur_ext（默认 40dp；渐进模糊越往下越弱，
     * 留一段让时间下方也足够模糊），并告诉 SystemUI 一侧（NcTopBlur）让通知列表的材质渐变跟着延长。
     * c 为 null（不适用）或关闭时恢复系统高度。
     */
    private void topBlur(View h, View c, int[] g) {
        View b = topBlurView(h);
        if (b == null) return;
        // 系统高度取 LayoutParams（updatePadding 按资源写入 120 / 160dp）：模糊视图平时是 GONE，
        // 不参与测量，测量高度为 0；重启系统界面后第一次上滑前从没测量过，按测量高度判定会不延长。
        // 不改 LayoutParams：测量高度保持系统值，顶栏容器高度与通知位置都不变
        android.view.ViewGroup.LayoutParams lp = b.getLayoutParams();
        int sys = lp != null && lp.height > 0 ? lp.height : b.getMeasuredHeight();
        int want = sys;
        boolean portrait = h.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
        if (c != null && topBlur && portrait && sys > 0) {
            int vis = g != null ? g[1] : c.getMeasuredHeight();
            int bottom = NcTopBlur.rootY(c) + vis + Math.round(blurExtDp * h.getResources().getDisplayMetrics().density);
            want = Math.max(sys, bottom - NcTopBlur.rootY(b));
        }
        synchronized (blurWant) {
            if (want > sys) blurWant.put(b, want);
            else blurWant.remove(b);
        }
        NcTopBlur.setBottom(want > sys ? NcTopBlur.rootY(b) + want : -1);
        stretch(b);
    }

    /** 只改布局高度（向下延长，父级不裁剪子视图）；父级重新布局后由 RelativeLayout.onLayout 的 Hook 再拉长。 */
    private void stretch(View b) {
        Integer w;
        synchronized (blurWant) {
            w = blurWant.get(b);
        }
        int want = w != null ? w : b.getMeasuredHeight();
        if (b.getVisibility() == View.GONE) return; // GONE 时父级不布局它；变为可见时父级重新布局，由 RelativeLayout.onLayout 的 Hook 拉长
        if (want > 0 && b.getHeight() != want) b.layout(b.getLeft(), b.getTop(), b.getRight(), b.getTop() + want);
    }

    /** 通知中心顶栏容器里的渐进模糊视图；控制中心的顶栏没有这个容器，返回 null。 */
    private View topBlurView(View h) {
        ViewParent p = h.getParent();
        for (int i = 0; i < 6 && p != null; i++, p = p.getParent()) {
            if (!CONTAINER.equals(p.getClass().getName())) continue;
            try {
                if (fTopBlur == null) {
                    Field f = p.getClass().getDeclaredField("mTopBlurView");
                    f.setAccessible(true);
                    fTopBlur = f;
                }
                Object v = fTopBlur.get(p);
                return v instanceof View ? (View) v : null;
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static int firstVisibleLeft(View v) {
        if (!(v instanceof android.view.ViewGroup)) return 0;
        android.view.ViewGroup g = (android.view.ViewGroup) v;
        int min = Integer.MAX_VALUE;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.getVisibility() == View.VISIBLE) min = Math.min(min, c.getLeft());
        }
        return min == Integer.MAX_VALUE ? 0 : min;
    }

    private static int landIconTop(View h) {
        int id = h.getResources().getIdentifier("status_bar_height", "dimen", "android");
        int sb = id == 0 ? 0 : h.getResources().getDimensionPixelSize(id);
        int y = 0;
        for (View v = h; v != null; ) {
            y += v.getTop();
            ViewParent p = v.getParent();
            v = p instanceof View ? (View) p : null;
        }
        return Math.max(0, sb + Math.round(8 * h.getResources().getDisplayMetrics().density) - y);
    }

    /** 竖屏：下移距离；横屏分栏：在所在半屏垂直居中。按布局位置计算（不含动画位移），测量与布局一致。 */
    private int topOffset(View h, int content) {
        if (h.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT) return offset(h);
        int y = 0;
        View v = h;
        while (v != null) {
            y += v.getTop();
            ViewParent p = v.getParent();
            v = p instanceof View ? (View) p : null;
        }
        int screenH = h.getResources().getDisplayMetrics().heightPixels;
        return Math.max(0, (screenH - content) / 2 - y - h.getPaddingTop());
    }

    private int offset(View h) {
        return Math.round(offsetDp * h.getResources().getDisplayMetrics().density);
    }

    private static boolean portrait(View h) {
        return h.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
    }

    private void refreshAll(boolean materialOnly) {
        List<View> hs;
        synchronized (headers) {
            hs = new ArrayList<>(headers.keySet());
        }
        for (View h : hs) {
            try {
                if (materialOnly) {
                    applyTextGlass(h);
                } else {
                    applyStyle(h);
                    h.requestLayout();
                }
            } catch (Throwable t) {
                Log.w(TAG, "nc header refresh failed", t);
            }
        }
    }

    private void load() {
        on = !"0".equals(Conf.get("persist.land.nc_bigclock", "1").trim());
        try {
            float v = Float.parseFloat(Conf.get("persist.land.nc_clock_scale", "2").trim());
            scale = Float.isNaN(v) ? 2f : Math.max(1f, Math.min(3f, v));
        } catch (Throwable t) {
            scale = 2f;
        }
        try {
            float v = Float.parseFloat(Conf.get("persist.land.nc_clock_offset", "42").trim());
            offsetDp = Float.isNaN(v) ? 42f : Math.max(0f, Math.min(200f, v));
        } catch (Throwable t) {
            offsetDp = 42f;
        }
        landSplit = !"0".equals(Conf.get("persist.land.nc_land_split", "1").trim());
        topBlur = !"0".equals(Conf.get("persist.land.nc_top_blur", "1").trim());
        dateOneLine = !"0".equals(Conf.get("persist.land.nc_date_oneline", "1").trim());
        lunarDate = "1".equals(Conf.get("persist.land.nc_date_lunar", "0").trim());
        textGlass.load();
        try {
            float v = Float.parseFloat(Conf.get("persist.land.nc_top_blur_ext", "40").trim());
            blurExtDp = Float.isNaN(v) ? 40f : Math.max(0f, Math.min(200f, v));
        } catch (Throwable t) {
            blurExtDp = 40f;
        }
        font = Conf.get("persist.land.nc_clock_font", "sys").trim();
        try {
            wght = Math.round(Float.parseFloat(Conf.get("persist.land.nc_clock_wght", "-1").trim()));
        } catch (Throwable t) {
            wght = -1;
        }
        if (wght > 0) wght = Math.max(100, Math.min(900, wght));
    }
}
