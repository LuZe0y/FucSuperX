package io.luze0y.islandglass;

import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.IntConsumer;

import io.luze0y.islandglass.SettingsActivity.Card;
import io.luze0y.islandglass.SettingsActivity.Prop;

/** 状态栏设置及预览。开关和样式选择只更新对应区域，保留正在编辑的位置。 */
final class StatusBarPage extends LinearLayout {
    static final String KEY_PREFIX = "persist.land.sb_capsule";
    private static final String[] STYLES = {"圆环", "三层环", "双侧点", "自定义"};
    private static final SbGlyph.Form[] FORMS = SbGlyph.Form.values();
    private static final String[] FORM_NAMES = {"圆环", "胶囊", "正方形", "环外信号"};
    private static final String[] WIDGETS = {"NONE", "LEVEL", "LEVEL_BOLT", "AUTO_NET", "WIFI", "WIFI2", "TYPE",
            "SIGNAL", "SIGNAL2", "PLANE", "BOLT"};
    private static final String[] WIDGET_NAMES = {"留空", "电量数字", "电量与闪电", "自动网络", "主 Wi-Fi", "副 Wi-Fi",
            "移动网络制式", "卡 1 信号", "卡 2 信号", "飞行模式", "充电闪电"};

    private static final String[] SCENES = {"双 WLAN", "5G · 快充", "飞行模式"};
    private static final SbGlyph.Data[] SAMPLES = createSamples();

    private final SettingsActivity ui;
    private final int titleColor, secondaryColor, accent, surface;
    private final LinearLayout controls;
    private Card customControls, signalControls, readoutSize, glassControls;
    private Options styles, forms, scenes;
    private Preview preview;
    private TextView styleDescription;
    private TextView topWidgetTitle, middleWidgetTitle;
    private int scene;
    private boolean showDualWifi;

    StatusBarPage(SettingsActivity ui, int titleColor, int secondaryColor, int accent, int surface, boolean hasPack) {
        super(ui);
        this.ui = ui;
        this.titleColor = titleColor;
        this.secondaryColor = secondaryColor;
        this.accent = accent;
        this.surface = surface;
        setOrientation(VERTICAL);

        Card master = ui.card(this);
        if (hasPack) {
            LayoutParams margin = (LayoutParams) master.getLayoutParams();
            margin.topMargin = dp(12);
            master.setLayoutParams(margin);
        }
        master.toggle("启用状态栏自定义", "应用于桌面和应用内的顶部状态栏，可同步所选图标样式到锁屏", KEY_PREFIX, "1");

        controls = new LinearLayout(ui);
        controls.setOrientation(VERTICAL);
        addView(controls, new LayoutParams(-1, -2));
        buildIcons();
        buildReadouts();
        buildGlass();
        refresh();
    }

    private void buildIcons() {
        ui.heading(controls, "图标与布局", true);
        Card iconCard = ui.card(controls);
        LinearLayout previewBox = iconCard.block("图标与读数预览", null, null);
        preview = new Preview(true);
        preview.setContentDescription("状态栏效果预览");
        preview.setBackground(rounded(surface, 12));
        LayoutParams previewLp = new LayoutParams(-1, dp(69));
        previewLp.topMargin = dp(10);
        previewBox.addView(preview, previewLp);
        scenes = new Options(SCENES, SCENES.length, false, i -> {
            scene = i;
            refresh();
        });
        previewBox.addView(scenes, rowSpacing());

        LinearLayout styleBox = iconCard.block("图标样式", null, null);
        Configuration config = getResources().getConfiguration();
        int columns = config.screenWidthDp >= 346 && config.fontScale < 1.3f ? 4 : 2;
        styles = new Options(STYLES, columns, true, i -> save("_style", String.valueOf(i + 1)));
        styleBox.addView(styles, rowSpacing());
        styleDescription = ui.text("", 13, secondaryColor, false);
        LayoutParams descriptionLp = new LayoutParams(-1, -2);
        descriptionLp.topMargin = dp(8);
        styleBox.addView(styleDescription, descriptionLp);
        iconCard.toggle("双 Wi-Fi 图标", "双 WLAN 同时连接时显示副 Wi-Fi", key("_dual_wifi"), "1");
        iconCard.toggle("锚定中轴", "开启后胶囊与左右原生图标垂直居中对齐", key("_center"), "0");
        iconCard.slider("垂直微调", "dp，正数下移，负数上移", key("_offset"), "0", -16f, 16f, 1f, false, 0);

        customControls = iconCard.group();
        LinearLayout formBox = customControls.block("外形", null, null);
        forms = new Options(FORM_NAMES, columns, true, i -> save("_form", FORMS[i].name()));
        formBox.addView(forms, rowSpacing());
        topWidgetTitle = customControls.choice("上方图标", null, key("_zone_top"), "LEVEL", WIDGETS, WIDGET_NAMES);
        middleWidgetTitle = customControls.choice("中间图标", null, key("_zone_mid"), "WIFI", WIDGETS, WIDGET_NAMES);
        customControls.choice("下方图标", null, key("_zone_bot"), "SIGNAL", WIDGETS, WIDGET_NAMES);
        iconCard.toggle("应用于锁屏状态栏", "用当前图标样式替换锁屏上的网络与电量图标", key("_keyguard"), "0");

        ui.heading(controls, "图标大小与颜色", true);
        Card sizing = ui.card(controls);
        sizing.slider("图标大小", "dp", key("_ring"), "32", 16f, 35f, 1f, false, 0);
        sizing.slider("电量轮廓粗细", "倍数", key("_ring_w"), "1", 0.5f, 1.6f, 0.05f, false, 2);
        sizing.toggle("按电池状态着色", "充电绿色，省电黄色，20% 以下红色", key("_color"), "0");
        signalControls = sizing.group();
        signalControls.slider("信号粗细", "倍数", key("_dot_w"), "1", 0.5f, 1.6f, 0.05f, false, 2);
    }

    private void buildReadouts() {
        ui.heading(controls, "时间与读数", true);
        Card card = ui.card(controls);
        card.toggle("时间移到右侧", "把左侧时钟移到自定义图标旁边", key("_clock_hide"), "0");
        card.toggle("网速", "上下行合计", key("_speed"), "1");
        card.toggle("电池温度", null, key("_temp"), "1");
        readoutSize = card.group();
        readoutSize.slider("文字大小", "倍数", key("_text"), "1", 0.6f, 1.4f, 0.05f, false, 2);
    }

    private void buildGlass() {
        ui.heading(controls, "液态玻璃背景", true);
        Card card = ui.card(controls);
        card.toggle("显示玻璃背景", "在状态栏下方铺一条玻璃胶囊", key("_bg"), "0");
        glassControls = card.group();

        Card surface = section(glassControls, "尺寸与底色");
        surface.slider("背景高度", "dp，最高到状态栏边缘", key("_h"), "32", 20f, 48f, 1f, false, 0);
        surface.segmented("底色", null, key("_tone"), "auto",
                new String[]{"auto", "dark", "light"}, new String[]{"跟随", "深色", "浅色"});
        surface.slider("底色浓度", null, key("_tint"), "0", 0f, 1f, 0.02f, false, 2);
        surface.slider("整体不透明度", null, key("_alpha"), "1", 0f, 1f, 0.05f, false, 2);

        Card texture = section(glassControls, "模糊与饱和度");
        texture.slider("模糊半径", null, key("_blur"), "0", 0f, 0.3f, 0.005f, false, 3);
        texture.slider("饱和度", null, key("_sat"), "20", 0f, 60f, 1f, false, 0);

        Card refraction = section(glassControls, "折射");
        refraction.slider("强度", "0 为关闭", key("_refr"), "300", 0f, 300f, 5f, false, 0);
        refraction.slider("范围", "距边缘的像素数", key("_refr_r"), "24", 0f, 120f, 1f, false, 0);

        Card highlight = section(glassControls, "边缘高光");
        highlight.slider("强度", "0 为关闭", key("_light"), "0.5", 0f, 1f, 0.05f, false, 2);
        highlight.slider("宽度", "px", key("_light_w"), "2", 0f, 8f, 1f, false, 0);
    }

    private Card section(Card parent, String name) {
        TextView title = ui.text(name, 13, accent, true);
        title.setAccessibilityHeading(true);
        title.setPadding(dp(14), dp(12), dp(14), dp(4));
        parent.addView(title, new LayoutParams(-1, -2));
        return parent.group();
    }

    void refresh() {
        boolean enabled = flag("", true);
        controls.setVisibility(enabled ? VISIBLE : GONE);
        if (!enabled) return;

        int style = SbGlyph.style(Prop.get(key("_style"), "1"));
        SbGlyph.Layout layout = SbGlyph.Layout.read(Prop::get);
        boolean custom = style == 4;
        showDualWifi = flag("_dual_wifi", true);
        boolean clock = flag("_clock_hide", false), speed = flag("_speed", true), temp = flag("_temp", true);
        customControls.setVisibility(custom ? VISIBLE : GONE);
        signalControls.setVisibility(!custom || layout.hasSignal() ? VISIBLE : GONE);
        readoutSize.setVisibility(clock || speed || temp ? VISIBLE : GONE);
        glassControls.setVisibility(flag("_bg", false) ? VISIBLE : GONE);
        styles.select(style - 1);
        scenes.select(scene);
        forms.select(layout.form().ordinal());
        boolean capsule = layout.form() == SbGlyph.Form.CAPSULE;
        topWidgetTitle.setText(capsule ? "右侧图标" : "上方图标");
        middleWidgetTitle.setText(capsule ? "左侧图标" : "中间图标");
        styleDescription.setText(switch (style) {
            case 2 -> "两圈内环分别显示两张 SIM 卡的信号。";
            case 3 -> "两张 SIM 卡的信号分列左右。";
            case 4 -> capsule ? "左右并排显示图标，底边可放信号点。" : "选择外形，再为上、中、下三个位置挑选图标。";
            default -> "电量在外圈，两张 SIM 卡的信号在下方。";
        });

        preview.update(style, layout, SAMPLES[scene],
                number("_ring", 32f, 16f, 35f), number("_ring_w", 1f, .5f, 1.6f),
                number("_dot_w", 1f, .5f, 1.6f), flag("_color", false),
                clock, speed, temp, number("_text", 1f, .6f, 1.4f));
        for (int i = 0; i < STYLES.length - 1; i++) {
            styles.thumbnails[i].showGlyph(i + 1, null, SAMPLES[0]);
        }
        styles.thumbnails[STYLES.length - 1].showGlyph(4, layout, SAMPLES[scene]);
        for (int i = 0; i < FORMS.length; i++) {
            forms.thumbnails[i].showGlyph(4, layout.withForm(FORMS[i]), SAMPLES[scene]);
        }
    }

    private static SbGlyph.Data[] createSamples() {
        SbGlyph.Data wlan = new SbGlyph.Data();
        wlan.level = 72;
        wlan.net = SbGlyph.NET_WIFI;
        wlan.wifiArcs = 3;
        wlan.wifi2 = 2;
        wlan.cellType = "5G";
        wlan.simCount = 2;
        wlan.signal[0] = 4;
        wlan.signal[1] = 2;

        SbGlyph.Data mobile = new SbGlyph.Data();
        mobile.level = 56;
        mobile.charging = mobile.quick = true;
        mobile.net = SbGlyph.NET_CELL;
        mobile.cellType = "5G";
        mobile.simCount = 2;
        mobile.signal[0] = 3;
        mobile.signal[1] = 1;

        SbGlyph.Data flight = new SbGlyph.Data();
        flight.level = 18;
        flight.airplane = true;
        return new SbGlyph.Data[]{wlan, mobile, flight};
    }

    private static String key(String suffix) {
        return KEY_PREFIX + suffix;
    }

    private static boolean flag(String suffix, boolean fallback) {
        return !"0".equals(Prop.get(key(suffix), fallback ? "1" : "0").trim());
    }

    private static float number(String suffix, float fallback, float min, float max) {
        return SbGlyph.number(Prop.get(key(suffix), String.valueOf(fallback)), fallback, min, max);
    }

    private void save(String suffix, String value) {
        if (!ui.setSetting(key(suffix), value)) ui.toast(SettingsActivity.WRITE_FAIL);
    }

    private int dp(float value) {
        return ui.dp(value);
    }

    private LayoutParams rowSpacing() {
        LayoutParams lp = new LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        return lp;
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }

    private final class Options extends LinearLayout {
        final LinearLayout[] tiles;
        final TextView[] labels;
        final Preview[] thumbnails;
        int selected = -1;

        Options(String[] names, int columns, boolean glyphs, IntConsumer pick) {
            super(ui);
            setOrientation(VERTICAL);
            tiles = new LinearLayout[names.length];
            labels = new TextView[names.length];
            thumbnails = glyphs ? new Preview[names.length] : null;
            LinearLayout row = null;
            for (int i = 0; i < names.length; i++) {
                if (i % columns == 0) {
                    row = new LinearLayout(ui);
                    row.setBaselineAligned(false);
                    LayoutParams rowLp = new LayoutParams(-1, -2);
                    if (i > 0) rowLp.topMargin = dp(6);
                    addView(row, rowLp);
                }
                int index = i;
                LinearLayout tile = new LinearLayout(ui);
                tile.setOrientation(VERTICAL);
                tile.setGravity(Gravity.CENTER);
                tile.setPadding(dp(3), dp(6), dp(3), dp(6));
                tile.setMinimumHeight(dp(48));
                tile.setFocusable(true);
                tile.setContentDescription(names[i]);
                tile.setOnClickListener(v -> pick.accept(index));
                LayoutParams lp = new LayoutParams(0, -1, 1f);
                if (i % columns != 0) lp.setMarginStart(dp(6));
                row.addView(tile, lp);
                tiles[i] = tile;
                if (glyphs) {
                    Preview thumb = new Preview(false);
                    tile.addView(thumb, new LayoutParams(-1, dp(34)));
                    thumbnails[i] = thumb;
                }
                TextView label = ui.text(names[i], 13, titleColor, false);
                label.setGravity(Gravity.CENTER);
                label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                tile.addView(label, new LayoutParams(-1, -2));
                labels[i] = label;
                drawTile(i, false);
            }
        }

        void select(int index) {
            if (selected == index) return;
            if (selected >= 0) drawTile(selected, false);
            selected = index;
            drawTile(index, true);
        }

        private void drawTile(int index, boolean checked) {
            LinearLayout tile = tiles[index];
            tile.setSelected(checked);
            int fill = checked ? (accent & 0xFFFFFF) | 0x16000000 : surface;
            GradientDrawable bg = rounded(fill, 10);
            if (checked) bg.setStroke(dp(1), accent);
            tile.setBackground(new RippleDrawable(ColorStateList.valueOf((accent & 0xFFFFFF) | 0x22000000),
                    bg, null));
            labels[index].setTextColor(checked ? accent : titleColor);
            if (thumbnails != null) {
                Preview thumb = thumbnails[index];
                thumb.color = checked ? accent : titleColor;
                thumb.invalidate();
            }
        }
    }

    private final class Preview extends View {
        private final SbGlyph glyph = new SbGlyph();
        private final SbReadouts readouts;
        private final boolean full;
        private SbGlyph.Data sample;
        private SbGlyph.Layout layout;
        private float ringDp, ringScale, dotScale, textScale, gap;
        private boolean colorful, clock, speed, temp;
        private int style, color = titleColor;

        Preview(boolean full) {
            super(ui);
            this.full = full;
            readouts = full ? new SbReadouts() : null;
            setImportantForAccessibility(full ? IMPORTANT_FOR_ACCESSIBILITY_YES : IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void showGlyph(int style, SbGlyph.Layout layout, SbGlyph.Data sample) {
            update(style, layout, sample, 22f, 1f, 1f, false, false, false, false, 1f);
        }

        void update(int style, SbGlyph.Layout layout, SbGlyph.Data sample, float ringDp, float ringScale, float dotScale,
                    boolean colorful, boolean clock, boolean speed, boolean temp, float textScale) {
            this.style = style;
            this.layout = layout;
            this.sample = sample;
            this.ringDp = ringDp;
            this.ringScale = ringScale;
            this.dotScale = dotScale;
            this.colorful = colorful;
            this.clock = clock;
            this.speed = speed;
            this.temp = temp;
            this.textScale = textScale;
            configure();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            configure();
        }

        private void configure() {
            if (sample == null || getWidth() == 0 || getHeight() == 0) return;
            float height = Math.min(getHeight(), dp(full ? 52 : 31));
            glyph.configure(height, dp(ringDp * (full ? 1.3f : 1f)), ringScale, dotScale, style, layout, showDualWifi);
            if (full) readouts.configure(height, textScale, clock, speed, temp);
            float textWidth = full ? readouts.width() : 0f;
            gap = textWidth > 0f ? height * .06f : 0f;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (sample == null) return;
            float textWidth = full ? readouts.width() : 0f;
            float contentWidth = textWidth + gap + glyph.width();
            float room = getWidth() - dp(full ? 20 : 4);
            if (contentWidth <= 0f || room <= 0f) return;
            float fit = Math.min(1f, room / contentWidth);
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            int saved = canvas.save();
            canvas.scale(fit, fit, cx, cy);
            float left = cx - contentWidth / 2f;
            if (textWidth > 0f) {
                readouts.draw(canvas, left + textWidth, cy, "09:41", "128 KB/s", "31.2°C", color);
            }
            glyph.draw(canvas, left + textWidth + gap + glyph.width() / 2f, cy, sample, color, colorful);
            canvas.restoreToCount(saved);
        }
    }
}
