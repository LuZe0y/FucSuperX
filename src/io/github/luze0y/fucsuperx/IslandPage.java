package io.github.luze0y.fucsuperx;

import android.content.Intent;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ViewParent;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Function;

import io.github.luze0y.fucsuperx.SettingsActivity.Card;
import io.github.luze0y.fucsuperx.SettingsActivity.Prop;

/** 原子岛设置页：液态玻璃材质、胶囊布局、普通通知上岛、实况通知白名单与排障。 */
final class IslandPage extends LinearLayout {
    private static final String PROP_GLASS_ON = "persist.land.island_glass_on";
    private static final String PROP_GLASS_TRANSPARENCY = "persist.land.island_glass_transparency";
    private static final String PROP_GLASS_BLUR = "persist.land.island_glass_blur";
    private static final String PROP_GLASS_SAT = "persist.land.island_glass_sat";
    private static final String PROP_GLASS_REFR = "persist.land.island_glass_refr";
    private static final String PROP_GLASS_REFR_R = "persist.land.island_glass_refr_r";
    private static final String PROP_GLASS_LIGHT = "persist.land.island_glass_light";
    private static final String PROP_GLASS_LIGHT_W = "persist.land.island_glass_light_w";
    private static final String PROP_GLASS_FPS = "persist.land.island_glass_fps";
    private static final String PROP_GLASS_AUTO_INVERT = "persist.land.island_glass_auto_invert";
    private static final String PROP_GLASS_ADAPTIVE = "persist.land.island_glass_adaptive";
    private static final String PROP_GLASS_MONET = "persist.land.island_glass_monet";
    private static final String PROP_GLASS_DEBUG = "persist.land.island_glass_debug";
    private static final String PROP_LEFT_SHIFT = "persist.land.island_left_shift";

    private final SettingsActivity ui;
    private final int cAccent;
    private boolean fineExpanded;

    IslandPage(SettingsActivity ui, int cAccent, boolean hasPack, boolean initialFineExpanded) {
        super(ui);
        this.ui = ui;
        this.cAccent = cAccent;
        this.fineExpanded = initialFineExpanded;
        setOrientation(VERTICAL);

        buildGlassCard(hasPack);
        buildLayoutCard();
        buildNoticeCard();
        buildWhitelistCard();
        buildDebugCard();
    }

    boolean isFineExpanded() {
        return fineExpanded;
    }

    /** 卡片 1：液态玻璃材质（关闭仅折叠参数，热生效不重启进程）。 */
    private void buildGlassCard(boolean hasPack) {
        ui.heading(this, I18n.t("液态玻璃材质"), hasPack);
        Card glassCard = ui.card(this);
        final Card[] glassGroupRef = new Card[1];
        boolean on = ui.flag(PROP_GLASS_ON, "1");
        glassCard.toggle(
                I18n.t("启用液态玻璃"),
                I18n.t("原生黑底半透液态玻璃，即时生效"),
                PROP_GLASS_ON,
                "1",
                enabled -> {
                    if (glassGroupRef[0] != null) {
                        glassGroupRef[0].setVisibility(enabled ? VISIBLE : GONE);
                    }
                });

        Card glassGroup = glassCard.group();
        glassGroupRef[0] = glassGroup;

        glassGroup.slider(
                I18n.t("底色透明度"),
                null,
                PROP_GLASS_TRANSPARENCY,
                "68",
                0f, 100f, 1f, false, 0, "%",
                v -> v > 80f
                        ? I18n.t("过透可能影响浅色背景可读性，可在精细调节中开启自动反相")
                        : I18n.t("越大越通透，0% 为纯黑"));
        glassGroup.slider(
                I18n.t("模糊半径"),
                I18n.t("0 为关闭"),
                PROP_GLASS_BLUR,
                "0.11",
                0f, 0.30f, 0.01f, false, 2);
        glassGroup.slider(
                I18n.t("饱和度"),
                null,
                PROP_GLASS_SAT,
                "38",
                0f, 100f, 1f, false, 0);
        glassGroup.toggle(
                I18n.t("胶囊与大卡分层"),
                I18n.t("小胶囊深黑沉稳，大卡上黑下透配底部凝光"),
                PROP_GLASS_ADAPTIVE,
                "1");
        glassGroup.toggle(
                I18n.t("莫奈取色光晕"),
                I18n.t("随专辑封面与应用图标叠加氛围光晕与彩边"),
                PROP_GLASS_MONET,
                "1");

        // 精细调节折叠区（默认收起）
        final TextView fineAction = ui.text(fineExpanded ? I18n.t("收起") : I18n.t("展开"), 13.5f, cAccent, true);
        final Card[] fineGroupRef = new Card[1];
        glassGroup.row(
                I18n.t("精细调节"),
                I18n.t("折射、高光、刷新率与自动反相"),
                fineAction,
                v -> {
                    fineExpanded = !fineExpanded;
                    fineAction.setText(fineExpanded ? I18n.t("收起") : I18n.t("展开"));
                    if (fineGroupRef[0] != null) {
                        fineGroupRef[0].setVisibility(fineExpanded ? VISIBLE : GONE);
                    }
                });

        Card fineGroup = glassGroup.group();
        fineGroupRef[0] = fineGroup;
        fineGroup.slider(I18n.t("折射强度"), I18n.t("0 为关闭"), PROP_GLASS_REFR, "55", 0f, 300f, 5f, false, 0);
        fineGroup.slider(I18n.t("折射范围"), I18n.t("距边缘像素"), PROP_GLASS_REFR_R, "22", 0f, 120f, 1f, false, 0);
        fineGroup.slider(I18n.t("边缘高光强度"), I18n.t("0 为关闭"), PROP_GLASS_LIGHT, "0.14", 0f, 1f, 0.01f, false, 2);
        fineGroup.slider(I18n.t("边缘高光宽度"), "px", PROP_GLASS_LIGHT_W, "5", 0f, 8f, 1f, false, 0);
        fineGroup.segmented(
                I18n.t("材质刷新率"),
                I18n.t("动画撕裂时可固定为屏幕刷新率"),
                PROP_GLASS_FPS,
                "0",
                new String[]{"0", "60", "90", "120", "144"},
                new String[]{I18n.t("自动"), "60", "90", "120", "144"});
        fineGroup.toggle(
                I18n.t("亮背景自动反相"),
                I18n.t("高透明度下白底页面自动反色文字"),
                PROP_GLASS_AUTO_INVERT,
                "0");
        fineGroup.setVisibility(fineExpanded ? VISIBLE : GONE);

        glassGroup.setVisibility(on ? VISIBLE : GONE);
        ui.footer(this, I18n.t("点按滑块右侧数值可恢复默认，修改即时生效。"));
    }

    /** 卡片 2：胶囊布局。 */
    private void buildLayoutCard() {
        ui.heading(this, I18n.t("胶囊布局"), true);
        Card layoutCard = ui.card(this);
        layoutCard.segmented(
                I18n.t("胶囊向左伸展"),
                I18n.t("避免与状态栏右侧内容挤压"),
                PROP_LEFT_SHIFT,
                "auto",
                new String[]{"auto", "on", "off"},
                new String[]{I18n.t("跟随右侧时间"), I18n.t("始终左伸"), I18n.t("关闭")});
    }

    /** 卡片 3：普通通知上岛（无需 system 作用域）。 */
    private void buildNoticeCard() {
        ui.heading(this, I18n.t("普通通知上岛"), true);
        Card notiCard = ui.card(this);
        final Card[] notiGroupRef = new Card[1];
        boolean notiOn = ui.flag(IslandNoticeConfig.PROP_ON, "0");
        notiCard.toggle(
                I18n.t("普通通知上岛"),
                I18n.t("将普通消息通知以胶囊送上原子岛"),
                IslandNoticeConfig.PROP_ON,
                "0",
                enabled -> {
                    if (notiGroupRef[0] != null) {
                        notiGroupRef[0].setVisibility(enabled ? VISIBLE : GONE);
                    }
                });

        Card notiGroup = notiCard.group();
        notiGroupRef[0] = notiGroup;

        final Card[] appsGroupRef = new Card[1];
        final TextView[] appsSummaryRef = new TextView[1];
        String mode = Prop.get(IslandNoticeConfig.PROP_MODE, IslandNoticeConfig.MODE_CUSTOM).trim();
        boolean isCustom = !IslandNoticeConfig.MODE_ALL.equalsIgnoreCase(mode);

        notiGroup.segmented(
                I18n.t("生效应用"),
                null,
                IslandNoticeConfig.PROP_MODE,
                IslandNoticeConfig.MODE_CUSTOM,
                new String[]{IslandNoticeConfig.MODE_CUSTOM, IslandNoticeConfig.MODE_ALL},
                new String[]{I18n.t("指定应用"), I18n.t("全部应用")},
                val -> {
                    boolean showApps = !IslandNoticeConfig.MODE_ALL.equalsIgnoreCase(val);
                    if (appsGroupRef[0] != null) {
                        appsGroupRef[0].setVisibility(showApps ? VISIBLE : GONE);
                    }
                    if (appsSummaryRef[0] != null) {
                        appsSummaryRef[0].setText(noticeAppsSummary());
                    }
                });

        Card appsGroup = notiGroup.group();
        appsGroupRef[0] = appsGroup;
        appsSummaryRef[0] = appsGroup.linkSummary(
                I18n.t("选择应用"),
                noticeAppsSummary(),
                () -> ui.startActivity(new Intent(ui, SettingsActivity.class)
                        .putExtra(SettingsActivity.EXTRA_PAGE, SettingsActivity.PAGE_ISLAND_NOTI)));
        appsGroup.setVisibility(isCustom ? VISIBLE : GONE);

        final Card[] durGroupRef = new Card[1];
        boolean autoHide = ui.flag(IslandNoticeConfig.PROP_AUTO_HIDE, "1");
        notiGroup.toggle(
                I18n.t("自动收回"),
                I18n.t("超时后自动收起胶囊，关闭则常驻直到通知清除"),
                IslandNoticeConfig.PROP_AUTO_HIDE,
                "1",
                enabled -> {
                    if (durGroupRef[0] != null) {
                        durGroupRef[0].setVisibility(enabled ? VISIBLE : GONE);
                    }
                });

        Card durGroup = notiGroup.group();
        durGroupRef[0] = durGroup;
        durGroup.slider(
                I18n.t("停留时长"),
                null,
                IslandNoticeConfig.PROP_DURATION,
                String.valueOf(IslandNoticeConfig.DURATION_DEF),
                IslandNoticeConfig.DURATION_MIN,
                IslandNoticeConfig.DURATION_MAX,
                1f, false, 0, "s");
        durGroup.setVisibility(autoHide ? VISIBLE : GONE);

        String[] prioVals = {
                IslandNoticeConfig.PRIO_HIGH,
                IslandNoticeConfig.PRIO_BALANCED,
                IslandNoticeConfig.PRIO_LOW,
                IslandNoticeConfig.PRIO_LOWEST
        };
        String[] prioLabels = {
                I18n.t("高于实况"),
                I18n.t("与实况同级"),
                I18n.t("低于实况"),
                I18n.t("最低")
        };
        String curPrio = Prop.get(IslandNoticeConfig.PROP_PRIORITY, IslandNoticeConfig.PRIO_LOW).trim();
        TextView prioTitle = notiGroup.choice(
                I18n.t("通知优先级"),
                prioritySummary(curPrio),
                IslandNoticeConfig.PROP_PRIORITY,
                IslandNoticeConfig.PRIO_LOW,
                prioVals,
                prioLabels);
        bindChoiceSummary(prioTitle, prioVals, prioLabels, IslandPage::prioritySummary);

        notiGroup.toggle(
                I18n.t("点击展开大卡"),
                I18n.t("点击胶囊展开通知详情，关闭则直接打开应用"),
                IslandNoticeConfig.PROP_BIG_CARD,
                "1");
        notiGroup.toggle(
                I18n.t("替代悬浮通知"),
                I18n.t("上岛时隐藏系统悬浮通知，避免重复弹窗"),
                IslandNoticeConfig.PROP_SUPPRESS_HU,
                "1");
        notiGroup.toggle(
                I18n.t("锁屏显示"),
                I18n.t("允许普通通知在锁屏状态上岛"),
                IslandNoticeConfig.PROP_LOCKSCREEN,
                "0");

        notiGroup.setVisibility(notiOn ? VISIBLE : GONE);
        ui.footer(this, I18n.t("自动排除常驻与实况通知，默认不抢占导航、通话或外卖等实况活动；实时生效无需重启。"));
    }

    private static String prioritySummary(String mode) {
        String m = mode == null ? "" : mode.trim();
        if (IslandNoticeConfig.PRIO_HIGH.equals(m)) {
            return I18n.t("普通通知占主胶囊，实况退居副胶囊");
        }
        if (IslandNoticeConfig.PRIO_BALANCED.equals(m)) {
            return I18n.t("与实况同级，按最新到达抢占主胶囊");
        }
        if (IslandNoticeConfig.PRIO_LOWEST.equals(m)) {
            return I18n.t("低于实况与音乐，不抢占媒体播放");
        }
        return I18n.t("实况稳居主胶囊，普通通知居副胶囊");
    }

    /** 监听 Card.choice 右侧选中值变化并同步刷新行副标题。 */
    private static void bindChoiceSummary(TextView titleView, String[] vals, String[] labels,
                                          Function<String, String> summaryOf) {
        if (titleView == null) return;
        ViewParent textsParent = titleView.getParent();
        if (!(textsParent instanceof LinearLayout)) return;
        LinearLayout texts = (LinearLayout) textsParent;
        if (texts.getChildCount() < 2 || !(texts.getChildAt(1) instanceof TextView)) return;
        final TextView summaryView = (TextView) texts.getChildAt(1);

        ViewParent rowParent = texts.getParent();
        if (!(rowParent instanceof LinearLayout)) return;
        LinearLayout row = (LinearLayout) rowParent;
        if (row.getChildCount() < 2 || !(row.getChildAt(1) instanceof LinearLayout)) return;
        LinearLayout right = (LinearLayout) row.getChildAt(1);
        if (right.getChildCount() < 1 || !(right.getChildAt(0) instanceof TextView)) return;
        TextView valueView = (TextView) right.getChildAt(0);

        valueView.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (s == null) return;
                String picked = s.toString();
                for (int i = 0; i < labels.length && i < vals.length; i++) {
                    if (picked.equals(labels[i])) {
                        summaryView.setText(summaryOf.apply(vals[i]));
                        return;
                    }
                }
            }
        });
    }

    private String noticeAppsSummary() {
        int count = IslandNoticeAppsPage.parsePackages(Prop.get(IslandNoticeConfig.PROP_PKGS, "")).size();
        return count == 0 ? I18n.t("未选择应用") : I18n.f("已选 %d 个应用", count);
    }

    /** 卡片 4：实况通知白名单。 */
    private void buildWhitelistCard() {
        ui.heading(this, I18n.t("实况通知白名单"), true);
        Card wlCard = ui.card(this);
        final Card[] wlGroupRef = new Card[1];
        boolean wlOn = ui.flag(IslandWhitelist.PROP_ON, "0");
        wlCard.toggle(
                I18n.t("开放实况通知白名单"),
                I18n.t("放行 Android 16 实况通知上岛，需在 LSPosed 勾选「系统框架」并重启"),
                () -> ui.flag(IslandWhitelist.PROP_ON, "0"),
                enabled -> {
                    if (!ui.setSetting(IslandWhitelist.PROP_ON, enabled ? "1" : "0")) return false;
                    if (wlGroupRef[0] != null) wlGroupRef[0].setVisibility(enabled ? VISIBLE : GONE);
                    if (enabled) ui.ensureSystemFrameworkScope();
                    return true;
                });

        Card wlGroup = wlCard.group();
        wlGroupRef[0] = wlGroup;
        final TextView[] appListSummaryRef = new TextView[1];
        Runnable syncSummary = () -> {
            if (appListSummaryRef[0] != null) {
                appListSummaryRef[0].setText(whitelistSummary());
            }
        };
        wlGroup.segmented(
                I18n.t("放行范围"),
                null,
                IslandWhitelist.PROP_MODE,
                IslandWhitelist.MODE_ALL,
                new String[]{IslandWhitelist.MODE_ALL, IslandWhitelist.MODE_CUSTOM},
                new String[]{I18n.t("全部应用"), I18n.t("指定应用")},
                val -> syncSummary.run());
        appListSummaryRef[0] = wlGroup.linkSummary(
                I18n.t("应用列表"),
                whitelistSummary(),
                () -> ui.startActivity(new Intent(ui, SettingsActivity.class)
                        .putExtra(SettingsActivity.EXTRA_PAGE, SettingsActivity.PAGE_ISLAND_WL)));
        wlGroup.setVisibility(wlOn ? VISIBLE : GONE);
        ui.footer(this, I18n.t("需在对应应用的「应用通知管理」开启「显示实时活动」才会真正上岛；仅支持适配了 Android 16 实况通知的应用。"));
    }

    private String whitelistSummary() {
        String mode = Prop.get(IslandWhitelist.PROP_MODE, IslandWhitelist.MODE_ALL).trim();
        if (IslandWhitelist.MODE_CUSTOM.equalsIgnoreCase(mode)) {
            int count = IslandWhitelistPage.parsePackages(Prop.get(IslandWhitelist.PROP_PKGS, "")).size();
            return I18n.f("已选 %d 个应用", count);
        }
        return I18n.t("查看已适配应用并前往授权");
    }

    /** 页底排障。 */
    private void buildDebugCard() {
        ui.heading(this, I18n.t("排障"), true);
        Card debugCard = ui.card(this);
        debugCard.toggle(
                I18n.t("诊断日志"),
                I18n.t("输出调试日志，排障时开启"),
                PROP_GLASS_DEBUG,
                "0");
    }
}
