package io.github.luze0y.fucsuperx;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.IntConsumer;

import io.github.luze0y.fucsuperx.SettingsActivity.Card;
import io.github.luze0y.fucsuperx.SettingsActivity.Prop;

/** 状态栏设置及预览。开关和样式选择只更新对应区域，保留正在编辑的位置。 */
final class StatusBarPage extends LinearLayout {
    static final String KEY_PREFIX = "persist.land.sb_capsule";
    private static final Typeface LABEL_SELECTED = Typeface.create(Typeface.DEFAULT, 600, false);
    private static final SbGlyph.Form[] FORMS = SbGlyph.Form.values();
    private static final String[] WIDGETS = {"NONE", "LEVEL", "LEVEL_BOLT", "AUTO_NET", "WIFI", "WIFI2", "TYPE",
            "SIGNAL", "SIGNAL2", "PLANE", "BOLT"};
    private static final String[] DRAINS = {"DOWN", "UP", "CW", "CCW"};
    private final SbGlyph.Data[] samples = createSamples();

    private final SettingsActivity ui;
    private final int titleColor, secondaryColor, accent, surface;
    private final TextView signalStackSummary, typeFontValue;
    private final Card signalStackControls, signalTypeControls;
    private final Card burnInControls, burnInPicker;
    private final LinearLayout controls;
    private Card customControls, signalControls, centerControls, speedStyleControls, readoutSize, glassControls;
    private Card ringControls, drainControls, iosControls, dualWifiControls, extraReadouts, iosClockControls;
    private IosLayout ios = IosLayout.DEFAULT;
    private Card classicPercent, outlinePercent;
    private final Card[] iosPanels = new Card[4];
    private Options iosTabs;
    private int iosTab;
    private TextView iosClockHint;
    private Options drains;
    private Options styles, forms, scenes;
    private Preview preview;
    private TextView styleDescription;
    private TextView topWidgetTitle, middleWidgetTitle;
    private Card capsuleCornerControls, topWidgetSize, middleWidgetSize, bottomWidgetSize;
    private Card capsuleUpperControls, capsuleUpperSize;
    private int scene;
    private boolean showDualWifi;
    private SbWifiGeometry.Style wifiStyle = SbWifiGeometry.Style.ROUNDED;

    StatusBarPage(SettingsActivity ui, int titleColor, int secondaryColor, int accent, int surface, boolean hasPack) {
        super(ui);
        this.ui = ui;
        this.titleColor = titleColor;
        this.secondaryColor = secondaryColor;
        this.accent = accent;
        this.surface = surface;
        setOrientation(VERTICAL);

        ui.heading(this, I18n.t("总开关"), hasPack);
        Card master = ui.card(this);
        master.toggle(I18n.t("启用状态栏自定义"), I18n.t("自定义顶部图标、读数与玻璃背景"), KEY_PREFIX, "1");

        ui.heading(this, I18n.t("防烧屏"), true);
        Card burnIn = ui.card(this);
        burnIn.toggle(I18n.t("状态栏防烧屏"), I18n.t("独立使用系统的像素位移，关闭后恢复系统默认策略"),
                SbBurnIn.PROP_ON, "1");
        burnInControls = burnIn.group();
        burnInControls.segmented(I18n.t("生效应用"), null, SbBurnIn.PROP_MODE, SbBurnIn.ALL,
                new String[]{SbBurnIn.ALL, SbBurnIn.CUSTOM}, new String[]{I18n.t("全部应用"), I18n.t("指定应用")});
        burnInPicker = burnInControls.group();
        int count = IslandAppPickerPage.parsePackages(Prop.get(SbBurnIn.PROP_PKGS, ""), null).size();
        burnInPicker.linkSummary(I18n.t("选择应用"),
                count == 0 ? I18n.t("未选择应用") : I18n.f("已选 %d 个应用", count),
                () -> ui.startActivity(new Intent(ui, SettingsActivity.class)
                        .putExtra(SettingsActivity.EXTRA_PAGE, SettingsActivity.PAGE_SB_BURN_IN)));

        ui.heading(this, I18n.t("原生状态栏"), true);
        Card nativeCard = ui.card(this);
        signalStackSummary = nativeCard.toggle(
                I18n.t("双卡信号堆叠"),
                "",
                SbSignalStack.PROP_ON,
                "0");
        signalStackControls = nativeCard.group();
        signalStackControls.toggle(
                I18n.t("隐藏网络制式"),
                I18n.t("不显示右侧 5G/4G 标，仅保留堆叠信号格"),
                SbSignalStack.PROP_HIDE_TYPE,
                "0");
        signalTypeControls = signalStackControls.group();
        typeFontValue = ui.valueText();
        signalTypeControls.row(
                I18n.t("网络制式字体"),
                I18n.t("跟随锁屏时同步锁屏字体"),
                ui.withChevron(typeFontValue),
                v -> showTypeFontPicker());
        signalTypeControls.slider(
                I18n.t("网络制式大小"),
                I18n.t("调节右侧网络制式图标大小，缩放时保持居中平行"),
                SbSignalStack.PROP_TYPE_SCALE,
                "100", 80f, 120f, 5f, false, 0, "%");

        controls = new LinearLayout(ui);
        controls.setOrientation(VERTICAL);
        addView(controls, new LayoutParams(-1, -2));
        buildIcons();
        buildIos();
        buildAppearance();
        buildAlignment();
        buildReadouts();
        buildGlass();
        ui.footer(this, I18n.t("点按滑块右侧数值可恢复默认。修改即时生效，无需 root。"));
        refresh();
    }

    private void buildIcons() {
        String[] sceneNames = {I18n.t("双 WLAN"), I18n.t("5G 快充"), I18n.t("飞行模式"),
                I18n.t("单卡"), I18n.t("无服务"), I18n.t("漫游")};
        String[] styleNames = {I18n.t("圆环"), I18n.t("三层环"), I18n.t("双侧点"), I18n.t("自定义"), "iOS"};
        String[] formNames = {I18n.t("圆环"), I18n.t("胶囊"), I18n.t("正方形"), I18n.t("环外信号")};
        String[] widgetNames = {I18n.t("留空"), I18n.t("电量数字"), I18n.t("电量与闪电"), I18n.t("自动网络"),
                I18n.t("主 Wi-Fi"), I18n.t("副 Wi-Fi"), I18n.t("网络制式"), I18n.t("卡 1 信号"),
                I18n.t("卡 2 信号"), I18n.t("飞行模式"), I18n.t("充电闪电")};

        ui.heading(controls, I18n.t("图标与样式"), true);
        Card iconCard = ui.card(controls);
        LinearLayout previewBox = iconCard.block(I18n.t("实时预览"), null, null);
        preview = new Preview(true);
        preview.setContentDescription(I18n.t("状态栏效果预览"));
        preview.setBackground(rounded(surface, 12));
        LayoutParams previewLp = new LayoutParams(-1, dp(74));
        previewLp.topMargin = dp(10);
        previewBox.addView(preview, previewLp);
        scenes = new Options(sceneNames, 3, false, i -> {
            if (scene == i) return;
            scene = i;
            refresh();
        });
        previewBox.addView(scenes, rowSpacing());

        LinearLayout styleBox = iconCard.block(I18n.t("图标样式"), null, null);
        Configuration config = getResources().getConfiguration();
        boolean compactLang = I18n.lang() == I18n.ZH;
        int columns = config.screenWidthDp >= (compactLang ? 346 : 360)
                && config.fontScale < (compactLang ? 1.3f : 1.2f) ? 4 : 2;
        styles = new Options(styleNames, columns == 4 && config.screenWidthDp >= 420 ? 5 : 3, true, i -> {
            if (i != styles.selected) save("_style", String.valueOf(i + 1));
        });
        styleBox.addView(styles, rowSpacing());
        styleDescription = ui.text("", 13, secondaryColor, false);
        styleDescription.setLineSpacing(dp(2), 1f);
        LayoutParams descriptionLp = new LayoutParams(-1, -2);
        descriptionLp.topMargin = dp(8);
        styleBox.addView(styleDescription, descriptionLp);

        customControls = iconCard.group();
        LinearLayout formBox = customControls.block(I18n.t("外形"), null, null);
        forms = new Options(formNames, columns, true, i -> {
            if (i != forms.selected) save("_form", FORMS[i].name());
        });
        formBox.addView(forms, rowSpacing());
        capsuleCornerControls = customControls.group();
        capsuleCornerControls.slider(I18n.t("R 角圆润度"), I18n.t("0% 保留旧轮廓，数值越大两端越圆"),
                SbGlyph.CAPSULE_ROUNDNESS, Integer.toString(SbGlyph.CAPSULE_ROUNDNESS_DEFAULT),
                0f, SbGlyph.CAPSULE_ROUNDNESS_MAX, 5f, false, 0, "%");
        customControls.choice(I18n.t("Wi-Fi 样式"), I18n.t("主、副 Wi-Fi 共用，开启锁屏同步时一并应用"),
                SbWifiGeometry.PROP_STYLE, "ROUNDED", new String[]{"ROUNDED", "XIAOMI", "VIVO"},
                new String[]{I18n.t("圆润 · 类苹果"), I18n.t("小米风格"), I18n.t("VIVO 四格")});
        customControls.subhead(I18n.t("槽位图标"));
        topWidgetTitle = customControls.choice(I18n.t("上方图标"), null, key("_zone_top"), "LEVEL", WIDGETS, widgetNames);
        topWidgetSize = addWidgetSize("_zone_top");
        middleWidgetTitle = customControls.choice(I18n.t("中间图标"), null, key("_zone_mid"), "WIFI", WIDGETS, widgetNames);
        middleWidgetSize = addWidgetSize("_zone_mid");
        capsuleUpperControls = customControls.group();
        capsuleUpperControls.choice(I18n.t("上方图标"), null, key("_zone_upper"), "NONE", WIDGETS, widgetNames);
        capsuleUpperSize = addWidgetSize(capsuleUpperControls, "_zone_upper");
        customControls.choice(I18n.t("下方图标"), null, key("_zone_bot"), "SIGNAL", WIDGETS, widgetNames);
        bottomWidgetSize = addWidgetSize("_zone_bot");
    }

    private Card addWidgetSize(String slot) {
        return addWidgetSize(customControls, slot);
    }

    private Card addWidgetSize(Card parent, String slot) {
        Card group = parent.group();
        group.slider(I18n.t("槽位大小"), null, key(slot + "_size"),
                Integer.toString(SbGlyph.SLOT_SIZE_DEFAULT), SbGlyph.SLOT_SIZE_MIN, SbGlyph.SLOT_SIZE_MAX,
                5f, false, 0, "%");
        return group;
    }

    private void buildIos() {
        iosControls = ui.card(controls);
        ((LayoutParams) iosControls.getLayoutParams()).topMargin = dp(12);
        iosTabs = new Options(new String[]{I18n.t("显示"), I18n.t("大小"), I18n.t("间距"), I18n.t("时钟")},
                4, false, i -> {
                    iosTab = i;
                    selectIosPanel();
                });
        iosTabs.setPadding(dp(12), dp(12), dp(12), dp(12));
        iosControls.addView(iosTabs, new LayoutParams(-1, -2));
        for (int i = 0; i < iosPanels.length; i++) iosPanels[i] = iosControls.group();
        selectIosPanel();
        Card display = iosPanels[0], sizesPanel = iosPanels[1], gapsPanel = iosPanels[2];
        String prefix = IosLayout.PREFIX;
        display.subhead(I18n.t("信号与电池"));
        display.toggle(I18n.t("大号网络制式"), I18n.t("使用移动数据时显示，空间不足时自动收起"), prefix + "type", "1");
        display.toggle(I18n.t("漫游标记"), I18n.t("任一卡漫游时显示 R"), prefix + "roaming", "0");
        display.segmented(I18n.t("电池样式"), null, prefix + "battery_style", "classic",
                new String[]{"classic", "ios26"}, new String[]{I18n.t("经典"), "iOS 26"});
        String[] positions = {"0", "1", "right"};
        String[] positionLabels = {I18n.t("隐藏"), I18n.t("电池内"), I18n.t("电池右侧")};
        classicPercent = display.group();
        classicPercent.segmented(I18n.t("电量数字"), null, prefix + "percent", "1", positions, positionLabels);
        outlinePercent = display.group();
        outlinePercent.segmented(I18n.t("电量数字"), null, prefix + "outline_percent", "0", positions, positionLabels);
        display.toggle(I18n.t("电池内显示闪电"), I18n.t("关闭后在电池左侧显示闪电"), prefix + "bolt", "1");
        display.toggle(I18n.t("附加读数"), I18n.t("沿用下方的网速和电池温度设置"), prefix + "readouts", "0");
        sizesPanel.subhead(I18n.t("图标大小"));
        String[] sizes = {"all", "signal", "wifi", "rat", "battery"};
        String[] names = {"整体大小", "移动信号", "Wi-Fi", "4G / 5G", "横向电池"};
        for (int i = 0; i < sizes.length; i++)
            sizesPanel.slider(I18n.t(names[i]), null, prefix + sizes[i],
                    Integer.toString(IosLayout.defaultScale(sizes[i])), 70, 130, 1, false, 0, "%");
        sizesPanel.slider(I18n.t("制式字重"), null, prefix + "rat_weight", "650", 100, 900, 50, false, 0);
        sizesPanel.slider(I18n.t("电量字重"), null, prefix + "battery_weight", "700", 100, 900, 50, false, 0);
        gapsPanel.subhead(I18n.t("图标间距"));
        String[] gaps = {"signal_wifi", "wifi_battery", "signal_rat", "rat_battery"};
        String[] titles = {"信号与 Wi-Fi", "Wi-Fi 与电池", "信号与制式", "制式与电池"};
        for (int i = 0; i < gaps.length; i++)
            gapsPanel.slider(I18n.t(titles[i]), null, prefix + gaps[i], "0", -3, 10, .1f, false, 1, " dp");
        gapsPanel.slider(I18n.t("右侧留白"), null, prefix + "inset", "0", 0, 20, .1f, false, 1, " dp");
        gapsPanel.slider(I18n.t("图标垂直偏移"), null, prefix + "offset", "0", -8, 8, .1f, false, 1, " dp");
        iosClockHint = ui.text(I18n.t("时间移至右侧时，请在下方调整读数大小"), 14, secondaryColor, false);
        iosClockHint.setPadding(dp(14), dp(12), dp(14), dp(14));
        iosPanels[3].addView(iosClockHint);
        iosClockControls = iosPanels[3].group();
        iosClockControls.subhead(I18n.t("左侧系统时钟"));
        iosClockControls.toggle(I18n.t("时钟后状态图标"), I18n.t("依次优先显示勿扰、静音、振动或闹钟"), prefix + "clock_status", "0");
        iosClockControls.slider(I18n.t("时钟大小"), I18n.t("0 跟随系统"), prefix + "clock_size", "0", 0, 30, .1f, false, 1, " dp");
        iosClockControls.slider(I18n.t("时钟字重"), I18n.t("0 跟随系统"), prefix + "clock_weight", "0", 0, 900, 100, false, 0);
        iosClockControls.slider(I18n.t("时钟水平偏移"), null, prefix + "clock_x", "0", -10, 10, .1f, false, 1, " dp");
        iosClockControls.slider(I18n.t("时钟垂直偏移"), null, prefix + "clock_y", "0", -10, 10, .1f, false, 1, " dp");
    }

    private void selectIosPanel() {
        iosTabs.select(iosTab);
        for (int i = 0; i < iosPanels.length; i++) iosPanels[i].setVisibility(i == iosTab ? VISIBLE : GONE);
    }

    private void buildAppearance() {
        ui.heading(controls, I18n.t("外观与大小"), true);
        Card sizing = ui.card(controls);
        ringControls = sizing.group();
        ringControls.slider(I18n.t("图标大小"), "dp", key("_ring"), "32", 10f, 35f, 1f, false, 0);
        ringControls.slider(I18n.t("电量环粗细"), I18n.t("倍数"), key("_ring_w"), "1", 0.5f, 1.6f, 0.05f, false, 2);
        signalControls = ringControls.group();
        signalControls.slider(I18n.t("信号粗细"), I18n.t("倍数"), key("_dot_w"), "1", 0.5f, 1.6f, 0.05f, false, 2);
        sizing.toggle(I18n.t("按电量着色"), I18n.t("充电绿、省电黄、20% 以下红"), key("_color"), "0");

        String[] drainLabels = {I18n.t("上·顺时针"), I18n.t("下·顺时针"), I18n.t("上·逆时针"), I18n.t("下·逆时针")};
        drains = new Options(drainLabels, 2, false, i -> {
            if (!DRAINS[i].equals(currentDrain())) save("_drain", DRAINS[i]);
        });
        drainControls = sizing.group();
        LinearLayout drainBox = drainControls.block(I18n.t("电量衰减方向"),
                I18n.t("圆环从顶部起算，顺时针向右、逆时针向左；胶囊与正方形按上、下起点"), null);
        drainBox.addView(drains, rowSpacing());
    }

    private void buildAlignment() {
        ui.heading(controls, I18n.t("显示与对齐"), true);
        Card align = ui.card(controls);
        dualWifiControls = align.group();
        dualWifiControls.toggle(I18n.t("双 Wi-Fi 图标"), I18n.t("双 WLAN 连接时显示副 Wi-Fi"), key("_dual_wifi"), "1");
        align.toggle(I18n.t("合并 VPN 显示"), I18n.t("VPN 连接时将主 Wi-Fi 或移动数据图标标蓝；没有可着色图标时保留系统 VPN 图标"),
                key("_merge_vpn"), "0");
        align.toggle(I18n.t("应用于锁屏状态栏"), I18n.t("同步当前图标样式到锁屏"), key("_keyguard"), "0");
        align.toggle(I18n.t("锚定中轴"), I18n.t("跟随原生图标内容中轴，微调独立叠加"), key("_center"), "0");
        centerControls = align.group();
        centerControls.slider(I18n.t("垂直微调"), I18n.t("dp，正数下移、负数上移"), key("_offset"), "0", -16f, 16f, 1f, false, 0);
        align.slider(I18n.t("自定义图标与左侧系统图标间距"),
                I18n.t("dp，负数拉近，正数拉远"), key("_gap"), Float.toString(SbCapsule.GAP_DEFAULT),
                SbCapsule.GAP_MIN, SbCapsule.GAP_MAX, 1f, false, 0);
    }

    private void buildReadouts() {
        ui.heading(controls, I18n.t("时间与读数"), true);
        Card card = ui.card(controls);
        card.toggle(I18n.t("时间移至右侧"), I18n.t("隐藏左侧时钟，显示在图标旁"), key("_clock_hide"), "0");
        extraReadouts = card.group();
        extraReadouts.toggle(I18n.t("网速"), I18n.t("上下行合计"), key("_speed"), "1");
        speedStyleControls = extraReadouts.group();
        speedStyleControls.choice(
                I18n.t("网速样式"),
                I18n.t("使用系统原生网速或自定义单行样式"),
                SbCapsule.PROP_SPEED_STYLE,
                SbCapsule.SPEED_CUSTOM,
                new String[]{SbCapsule.SPEED_CUSTOM, SbCapsule.SPEED_NATIVE},
                new String[]{I18n.t("自定义"), I18n.t("系统原生")});
        extraReadouts.toggle(I18n.t("电池温度"), null, key("_temp"), "1");
        readoutSize = card.group();
        readoutSize.slider(I18n.t("文字大小"), I18n.t("倍数"), key("_text"), "1", 0.6f, 1.4f, 0.05f, false, 2);
    }

    private void buildGlass() {
        ui.heading(controls, I18n.t("液态玻璃背景"), true);
        Card card = ui.card(controls);
        card.toggle(I18n.t("显示玻璃背景"), I18n.t("在状态栏下方叠加玻璃胶囊"), key("_bg"), "0");
        glassControls = card.group();

        glassControls.subhead(I18n.t("尺寸与底色"));
        glassControls.slider(I18n.t("背景高度"), I18n.t("dp，不超过状态栏高度"), key("_h"), "32", 20f, 48f, 1f, false, 0);
        glassControls.segmented(I18n.t("底色"), null, key("_tone"), "auto",
                new String[]{"auto", "dark", "light"},
                new String[]{I18n.t("跟随"), I18n.t("深色"), I18n.t("浅色")});
        glassControls.slider(I18n.t("底色浓度"), null, key("_tint"), "0", 0f, 1f, 0.02f, false, 2);
        glassControls.slider(I18n.t("整体不透明度"), null, key("_alpha"), "1", 0f, 1f, 0.05f, false, 2);

        glassControls.subhead(I18n.t("模糊与饱和度"));
        glassControls.slider(I18n.t("模糊半径"), null, key("_blur"), "0", 0f, 0.3f, 0.005f, false, 3);
        glassControls.slider(I18n.t("饱和度"), null, key("_sat"), "20", 0f, 60f, 1f, false, 0);

        glassControls.subhead(I18n.t("折射"));
        glassControls.slider(I18n.t("强度"), I18n.t("0 为关闭"), key("_refr"), "300", 0f, 300f, 5f, false, 0);
        glassControls.slider(I18n.t("范围"), I18n.t("距边缘像素"), key("_refr_r"), "24", 0f, 120f, 1f, false, 0);

        glassControls.subhead(I18n.t("边缘高光"));
        glassControls.slider(I18n.t("强度"), I18n.t("0 为关闭"), key("_light"), "0.5", 0f, 1f, 0.05f, false, 2);
        glassControls.slider(I18n.t("宽度"), "px", key("_light_w"), "2", 0f, 8f, 1f, false, 0);
    }

    void refresh() {
        burnInControls.setVisibility(ui.flag(SbBurnIn.PROP_ON, "1") ? VISIBLE : GONE);
        burnInPicker.setVisibility(SbBurnIn.CUSTOM.equals(Prop.get(SbBurnIn.PROP_MODE, SbBurnIn.ALL).trim())
                ? VISIBLE : GONE);
        boolean enabled = flag("", true);
        boolean keyguard = flag("_keyguard", false);
        signalStackSummary.setText(!enabled
                ? I18n.t("双卡信号上下合并为一个图标，单卡保持原样")
                : keyguard
                        ? I18n.t("关闭自定义状态栏或锁屏同步后生效")
                        : I18n.t("当前仅在锁屏生效，顶栏由自定义状态栏接管"));
        boolean stackOn = ui.flag(SbSignalStack.PROP_ON, "0");
        boolean hideType = ui.flag(SbSignalStack.PROP_HIDE_TYPE, "0");
        signalStackControls.setVisibility(stackOn ? VISIBLE : GONE);
        signalTypeControls.setVisibility(stackOn && !hideType ? VISIBLE : GONE);
        typeFontValue.setText(fontLabel(Prop.get(SbSignalStack.PROP_TYPE_FONT, "sys")));
        controls.setVisibility(enabled ? VISIBLE : GONE);
        if (!enabled) return;

        int style = SbGlyph.style(Prop.get(key("_style"), "1"));
        SbGlyph.Layout layout = SbGlyph.Layout.read(Prop::get);
        boolean custom = style == 4;
        showDualWifi = flag("_dual_wifi", true);
        wifiStyle = SbWifiGeometry.Style.read(Prop.get(SbWifiGeometry.PROP_STYLE, "ROUNDED"));
        boolean clock = flag("_clock_hide", false), speed = flag("_speed", true), temp = flag("_temp", true);
        boolean horizontal = style == IosLayout.STYLE;
        ios = new IosLayout(Prop::get);
        classicPercent.setVisibility(ios.outlineBattery ? GONE : VISIBLE);
        outlinePercent.setVisibility(ios.outlineBattery ? VISIBLE : GONE);
        iosControls.setVisibility(horizontal ? VISIBLE : GONE);
        iosClockControls.setVisibility(!clock ? VISIBLE : GONE);
        iosClockHint.setVisibility(clock ? VISIBLE : GONE);
        ringControls.setVisibility(horizontal ? GONE : VISIBLE);
        dualWifiControls.setVisibility(horizontal ? GONE : VISIBLE);
        drainControls.setVisibility(horizontal ? GONE : VISIBLE);
        extraReadouts.setVisibility(!horizontal || ios.readouts ? VISIBLE : GONE);
        if (horizontal && !ios.readouts) speed = temp = false;
        boolean customSpeed = speed && !SbCapsule.SPEED_NATIVE.equals(
                Prop.get(SbCapsule.PROP_SPEED_STYLE, SbCapsule.SPEED_CUSTOM).trim());
        customControls.setVisibility(custom ? VISIBLE : GONE);
        signalControls.setVisibility(!custom || layout.hasSignal() ? VISIBLE : GONE);
        centerControls.setVisibility(flag("_center", false) ? VISIBLE : GONE);
        speedStyleControls.setVisibility(speed ? VISIBLE : GONE);
        readoutSize.setVisibility(clock || customSpeed || temp ? VISIBLE : GONE);
        glassControls.setVisibility(flag("_bg", false) ? VISIBLE : GONE);
        styles.select(style - 1);
        scenes.select(scene);
        forms.select(layout.form().ordinal());
        boolean capsule = layout.form() == SbGlyph.Form.CAPSULE;
        capsuleCornerControls.setVisibility(capsule ? VISIBLE : GONE);
        capsuleUpperControls.setVisibility(capsule ? VISIBLE : GONE);
        capsuleUpperSize.setVisibility(layout.capsuleUpper() == SbGlyph.Widget.NONE ? GONE : VISIBLE);
        topWidgetTitle.setText(capsule ? I18n.t("右侧图标") : I18n.t("上方图标"));
        middleWidgetTitle.setText(capsule ? I18n.t("左侧图标") : I18n.t("中间图标"));
        topWidgetSize.setVisibility(layout.top() == SbGlyph.Widget.NONE ? GONE : VISIBLE);
        middleWidgetSize.setVisibility(layout.middle() == SbGlyph.Widget.NONE ? GONE : VISIBLE);
        bottomWidgetSize.setVisibility(layout.bottom() == SbGlyph.Widget.NONE ? GONE : VISIBLE);
        styleDescription.setText(switch (style) {
            case IosLayout.STYLE -> I18n.t("圆角信号格、扇形 Wi-Fi 与横向电池。单卡一排，双卡上下排列。");
            case 2 -> I18n.t("两圈内环分别显示双卡信号");
            case 3 -> I18n.t("双卡信号分列圆环左右");
            case 4 -> capsule ? I18n.t("左右排布图标，上下边可独立放置图标或信号点") : I18n.t("选择外形并指定上、中、下槽位图标");
            default -> I18n.t("外圈显示电量，下方显示双卡信号");
        });

        boolean vpnPreview = flag("_merge_vpn", false);
        for (SbGlyph.Data sample : samples) sample.vpn = vpnPreview;
        SbGlyph.Drain drain = SbGlyph.Drain.read(Prop.get(key("_drain"), "AUTO"));
        drains.select(indexOf(DRAINS, currentDrain()));
        preview.update(style, layout, samples[scene],
                number("_ring", 32f, 10f, 35f), number("_ring_w", 1f, .5f, 1.6f),
                number("_dot_w", 1f, .5f, 1.6f), flag("_color", false),
                clock, customSpeed, temp, number("_text", 1f, .6f, 1.4f), drain);
        for (int i = 0; i < 3; i++) {
            styles.thumbnails[i].showGlyph(i + 1, null, samples[0], drain);
        }
        styles.thumbnails[3].showGlyph(4, layout, samples[scene], drain);
        styles.thumbnails[4].showGlyph(IosLayout.STYLE, null, samples[scene], drain);
        for (int i = 0; i < FORMS.length; i++) {
            forms.thumbnails[i].showGlyph(4, layout.withForm(FORMS[i]), samples[scene], drain);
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
        SbGlyph.Data single = new SbGlyph.Data();
        single.level = 100;
        single.net = SbGlyph.NET_CELL;
        single.cellType = "5GA";
        single.simCount = 1;
        single.signal[0] = 4;
        SbGlyph.Data offline = new SbGlyph.Data();
        offline.level = 9;
        offline.simCount = 1;
        SbGlyph.Data roaming = new SbGlyph.Data();
        roaming.level = 42;
        roaming.roaming = true;
        roaming.net = SbGlyph.NET_CELL;
        roaming.cellType = "4G";
        roaming.simCount = 2;
        roaming.signal[1] = 3;
        return new SbGlyph.Data[]{wlan, mobile, flight, single, offline, roaming};
    }

    private static int fontIndex(String value) {
        if (value == null || value.isEmpty()) return 0;
        String bare = value.endsWith(".ttf") ? value.substring(0, value.length() - 4) : value;
        String[] vals = SettingsActivity.CLOCK_FONT_VALUES;
        for (int i = 0; i < vals.length; i++) {
            if (vals[i].equalsIgnoreCase(value) || vals[i].equalsIgnoreCase(bare)) return i;
        }
        return -1;
    }

    private static String fontLabel(String value) {
        String trimmed = value == null ? "" : value.trim();
        String[] labels = SettingsActivity.clockFontLabels();
        int idx = fontIndex(trimmed);
        if (idx >= 0) return labels[idx];
        if (trimmed.isEmpty()) return labels[0];
        return trimmed.endsWith(".ttf") ? trimmed.substring(0, trimmed.length() - 4) : trimmed;
    }

    private void showTypeFontPicker() {
        String[] vals = SettingsActivity.CLOCK_FONT_VALUES;
        String[] labels = SettingsActivity.clockFontLabels();
        int sel = fontIndex(Prop.get(SbSignalStack.PROP_TYPE_FONT, "sys").trim());

        LinearLayout list = new LinearLayout(ui);
        list.setOrientation(VERTICAL);
        final SettingsActivity.GlassDialog[] dialogRef = new SettingsActivity.GlassDialog[1];
        for (int i = 0; i < vals.length; i++) {
            final int which = i;
            boolean checked = i == sel;
            LinearLayout row = new LinearLayout(ui);
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(50));
            row.setPadding(dp(10), dp(6), dp(10), dp(6));

            StateListDrawable sl = new StateListDrawable();
            GradientDrawable pressed = rounded(ui.pressColor(), 14);
            sl.addState(new int[]{android.R.attr.state_pressed}, pressed);
            sl.addState(new int[0], new ColorDrawable(Color.TRANSPARENT));
            row.setBackground(sl);

            LinearLayout badge = new LinearLayout(ui);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(rounded(checked ? (accent & 0xFFFFFF) | 0x1A000000 : surface, 8));
            SettingsActivity.GlyphPreview sample = ui.new GlyphPreview(
                    ui, "5G", SettingsActivity.previewFace(vals[i]), checked ? accent : titleColor, 17f);
            badge.addView(sample, new LayoutParams(-2, dp(24)));
            LayoutParams badgeLp = new LayoutParams(dp(50), dp(30));
            badgeLp.rightMargin = dp(12);
            row.addView(badge, badgeLp);

            TextView name = ui.text(labels[i], 16, checked ? accent : titleColor, false);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(name, new LayoutParams(0, -2, 1f));

            TextView check = ui.text("✓", 17, accent, true);
            check.setVisibility(checked ? VISIBLE : INVISIBLE);
            LayoutParams checkLp = new LayoutParams(-2, -2);
            checkLp.leftMargin = dp(12);
            row.addView(check, checkLp);

            row.setOnClickListener(v -> {
                if (dialogRef[0] != null) dialogRef[0].dismiss();
                if (!ui.setSetting(SbSignalStack.PROP_TYPE_FONT, vals[which])) {
                    ui.toast(I18n.t(SettingsActivity.WRITE_FAIL));
                }
            });
            list.addView(row, new LayoutParams(-1, -2));
        }

        dialogRef[0] = ui.new DialogBuilder()
                .setTitle(I18n.t("网络制式字体"))
                .setView(list)
                .setNegativeButton(I18n.t("取消"), null)
                .show();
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

    private static String currentDrain() {
        SbGlyph.Drain d = SbGlyph.Drain.read(Prop.get(key("_drain"), "AUTO"));
        return d == SbGlyph.Drain.AUTO ? DRAINS[1] : d.name();
    }

    private static int indexOf(String[] values, String value) {
        for (int i = 0; i < values.length; i++) if (values[i].equals(value)) return i;
        return 0;
    }

    private void save(String suffix, String value) {
        if (!ui.setSetting(key(suffix), value)) ui.toast(I18n.t(SettingsActivity.WRITE_FAIL));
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
        private final boolean glyphs;
        int selected = -1;

        Options(String[] names, int columns, boolean glyphs, IntConsumer pick) {
            super(ui);
            this.glyphs = glyphs;
            setOrientation(VERTICAL);
            tiles = new LinearLayout[names.length];
            labels = new TextView[names.length];
            thumbnails = glyphs ? new Preview[names.length] : null;
            boolean zh = I18n.lang() == I18n.ZH;
            int padH = dp(zh ? (glyphs ? 4 : 6) : (glyphs ? 3 : 4));
            int padV = dp(glyphs ? 8 : 6);
            int minH = dp(glyphs ? 54 : 38);
            float labelSp = zh ? 13f : (glyphs ? 11.5f : 12f);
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
                tile.setPadding(padH, padV, padH, padV);
                tile.setMinimumHeight(minH);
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
                TextView label = ui.text(names[i], labelSp, titleColor, false);
                label.setGravity(Gravity.CENTER);
                label.setMaxLines(zh ? 1 : 2);
                label.setEllipsize(TextUtils.TruncateAt.END);
                label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                LayoutParams labelLp = new LayoutParams(-1, -2);
                if (glyphs) labelLp.topMargin = dp(2);
                tile.addView(label, labelLp);
                labels[i] = label;
                drawTile(i, false);
            }
        }

        void select(int index) {
            if (index < 0 || index >= tiles.length || selected == index) return;
            if (selected >= 0) drawTile(selected, false);
            selected = index;
            drawTile(index, true);
        }

        private void drawTile(int index, boolean checked) {
            LinearLayout tile = tiles[index];
            tile.setSelected(checked);
            int radius = glyphs ? 12 : 10;
            int fill = checked ? (accent & 0xFFFFFF) | 0x1A000000 : surface;
            GradientDrawable bg = rounded(fill, radius);
            if (checked) bg.setStroke(Math.max(1, dp(1.5f)), accent);
            tile.setBackground(new RippleDrawable(ColorStateList.valueOf((accent & 0xFFFFFF) | 0x22000000),
                    bg, rounded(0xFFFFFFFF, radius)));
            TextView label = labels[index];
            label.setTextColor(checked ? accent : titleColor);
            label.setTypeface(checked ? LABEL_SELECTED : Typeface.DEFAULT);
            if (thumbnails != null) {
                Preview thumb = thumbnails[index];
                thumb.color = checked ? accent : titleColor;
                thumb.invalidate();
            }
        }
    }

    private final class Preview extends View {
        private final Paint clockPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float clockWidth;
        private final SbGlyph glyph = new SbGlyph();
        private final SbReadouts readouts;
        private final boolean full;
        private SbGlyph.Data sample;
        private SbGlyph.Layout layout;
        private float ringDp, ringScale, dotScale, textScale, gap;
        private boolean colorful, clock, speed, temp;
        private SbGlyph.Drain drain = SbGlyph.Drain.AUTO;
        private int style, color = titleColor;

        Preview(boolean full) {
            super(ui);
            this.full = full;
            readouts = full ? new SbReadouts() : null;
            setImportantForAccessibility(full ? IMPORTANT_FOR_ACCESSIBILITY_YES : IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void showGlyph(int style, SbGlyph.Layout layout, SbGlyph.Data sample) {
            showGlyph(style, layout, sample, SbGlyph.Drain.AUTO);
        }

        void showGlyph(int style, SbGlyph.Layout layout, SbGlyph.Data sample, SbGlyph.Drain drain) {
            update(style, layout, sample, 22f, 1f, 1f, false, false, false, false, 1f, drain);
        }

        void update(int style, SbGlyph.Layout layout, SbGlyph.Data sample, float ringDp, float ringScale, float dotScale,
                    boolean colorful, boolean clock, boolean speed, boolean temp, float textScale) {
            update(style, layout, sample, ringDp, ringScale, dotScale, colorful, clock, speed, temp, textScale, SbGlyph.Drain.AUTO);
        }

        void update(int style, SbGlyph.Layout layout, SbGlyph.Data sample, float ringDp, float ringScale, float dotScale,
                    boolean colorful, boolean clock, boolean speed, boolean temp, float textScale, SbGlyph.Drain drain) {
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
            this.drain = drain == null ? SbGlyph.Drain.AUTO : drain;
            configure();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            configure();
        }

        private void configure() {
            if (sample == null || (style == 4 && layout == null) || getWidth() <= 0 || getHeight() <= 0) return;
            float height = Math.min(getHeight(), dp(full ? 52 : 31));
            clockWidth = 0;
            if (style == IosLayout.STYLE) {
                float density = getResources().getDisplayMetrics().density * (full ? 1.3f : 1f);
                IosLayout.Row row = ios.new Row(sample.roaming, sample.charging, false, sample.level);
                glyph.configureIos(ios, row, height, density, ios.hasNetwork(sample.net, sample.airplane, sample.cellType), Float.MAX_VALUE);
                if (full && !clock) {
                    clockPaint.setColor(color);
                    clockPaint.setTextSize((ios.clockSize == 0 ? 15 : ios.clockSize) * density);
                    clockPaint.setTypeface(Typeface.create(Typeface.DEFAULT, ios.clockWeight == 0 ? 600 : ios.clockWeight, false));
                    clockWidth = clockPaint.measureText("09:41") + 26 * density;
                }
            } else {
                glyph.configure(height, dp(ringDp * (full ? 1.3f : 1f)), ringScale, dotScale, style, layout, showDualWifi, drain, wifiStyle);
            }
            if (full) readouts.configure(height, textScale, clock, speed, temp);
            float textWidth = full ? readouts.width() : 0f;
            gap = textWidth > 0f ? height * .06f : 0f;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (sample == null || (style == 4 && layout == null) || getWidth() <= 0 || getHeight() <= 0) return;
            float textWidth = full ? readouts.width() : 0f;
            float contentWidth = clockWidth + textWidth + gap + glyph.width();
            float room = getWidth() - dp(full ? 20 : 4);
            if (contentWidth <= 0f || room <= 0f) return;
            float fit = Math.min(1f, room / contentWidth);
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            int saved = canvas.save();
            canvas.scale(fit, fit, cx, cy);
            float left = cx - contentWidth / 2f;
            if (clockWidth > 0) {
                float density = getResources().getDisplayMetrics().density * 1.3f;
                float baseline = cy - (clockPaint.ascent() + clockPaint.descent()) / 2;
                canvas.drawText("09:41", left + (10 + ios.clockX) * density, baseline + ios.clockY * density, clockPaint);
                left += clockWidth;
            }
            if (textWidth > 0f) {
                readouts.draw(canvas, left + textWidth, cy, "09:41", "128 KB/s", "31.2°C", color);
            }
            glyph.draw(canvas, left + textWidth + gap + glyph.width() / 2f, cy, sample, color, colorful);
            canvas.restoreToCount(saved);
        }
    }
}
