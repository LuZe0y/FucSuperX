package io.github.luze0y.fucsuperx;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.github.luze0y.fucsuperx.SettingsActivity.Card;
import io.github.luze0y.fucsuperx.SettingsActivity.Prop;

/**
 * 原子岛实况通知白名单应用管理子页。
 * 后台扫描已安装应用，置顶展示声明 POST_PROMOTED_NOTIFICATIONS 的应用，
 * 支持搜索、指定应用模式开关勾选，以及一键跳转系统「应用通知管理」开启「显示实时活动」。
 */
final class IslandWhitelistPage extends IslandAppPickerPage {
    private final boolean dark;
    private final boolean customMode;

    private final List<AppItem> promotedApps = new ArrayList<>();
    private final List<AppItem> otherApps = new ArrayList<>();

    private TextView otherSummaryView;
    private boolean otherExpanded;

    IslandWhitelistPage(SettingsActivity ui, boolean dark, int cCard, int cTitle, int cSummary,
                        int cDivider, int cAccent, int cTrackOff, String initialQuery, boolean initialOtherExpanded) {
        super(ui, cCard, cTitle, cSummary, cDivider, cAccent, cTrackOff, initialQuery,
                isCustomMode(), "fsx-wl", parsePackages(Prop.get(IslandWhitelist.PROP_PKGS, "")));
        this.dark = dark;
        this.customMode = isCustomMode();
        this.otherExpanded = initialOtherExpanded;
        startLoading();
    }

    private static boolean isCustomMode() {
        String mode = Prop.get(IslandWhitelist.PROP_MODE, IslandWhitelist.MODE_ALL).trim();
        return IslandWhitelist.MODE_CUSTOM.equalsIgnoreCase(mode);
    }

    boolean isOtherExpanded() {
        return otherExpanded;
    }

    static Set<String> parsePackages(String raw) {
        return IslandAppPickerPage.parsePackages(raw, IslandWhitelist::isIgnoredSystemPkg);
    }

    @Override
    protected List<AppItem> scanApps(PackageManager pm, Set<String> selectedSnapshot, Locale sortLocale) {
        List<AppItem> scanned = new ArrayList<>();
        Set<String> launcherPkgs = queryLauncherPackages(pm);
        List<PackageInfo> packages = queryInstalledPackages(pm);
        if (packages != null) {
            for (PackageInfo pi : packages) {
                if (destroyed || Thread.currentThread().isInterrupted()) return Collections.emptyList();
                String pkg = pi.packageName;
                ApplicationInfo ai = pi.applicationInfo;
                if (pkg == null || pkg.isEmpty() || ai == null) continue;
                if (IslandWhitelist.isIgnoredSystemPkg(pkg)) continue;

                boolean hasPromoted = hasPromotedPermission(pi.requestedPermissions);
                boolean hasLauncher = launcherPkgs.contains(pkg);
                if (!hasPromoted && isSystemApp(ai) && !hasLauncher && !selectedSnapshot.contains(pkg)) {
                    continue;
                }
                scanned.add(new AppItem(pkg, loadAppLabel(pm, ai, pkg), hasPromoted));
            }
        }
        Comparator<AppItem> cmp = labelComparator(sortLocale);
        Collections.sort(scanned, cmp);
        return scanned;
    }

    @Override
    protected void onAppsLoaded(List<AppItem> apps) {
        promotedApps.clear();
        otherApps.clear();
        for (AppItem item : apps) {
            if (item.promoted) promotedApps.add(item);
            else otherApps.add(item);
        }
    }

    @Override
    protected void onRenderLists(String q, boolean searching, int gen) {
        otherSummaryView = null;

        List<AppItem> matchPromoted = filterItems(promotedApps, q);
        List<AppItem> matchOther = filterItems(otherApps, q);

        if (searching && matchPromoted.isEmpty() && matchOther.isEmpty()) {
            showEmptyCard(I18n.t("未找到匹配的应用"));
            addFooter();
            return;
        }

        // 第一组：已适配实况通知
        if (!searching || !matchPromoted.isEmpty()) {
            ui.heading(listContainer, I18n.f("已适配实况通知（%d）", matchPromoted.size()), false);
            Card promotedCard = ui.card(listContainer);
            if (matchPromoted.isEmpty()) {
                TextView empty = ui.text(I18n.t("未检测到声明实况通知权限的应用"), 14f, cSummary, false);
                empty.setPadding(dp(14), dp(18), dp(14), dp(18));
                promotedCard.addView(empty, new LayoutParams(-1, -2));
            } else {
                for (int i = 0; i < matchPromoted.size(); i++) {
                    if (i > 0) addDivider(promotedCard);
                    promotedCard.addView(buildAppRow(matchPromoted.get(i), gen), new LayoutParams(-1, -2));
                }
            }
        }

        // 第二组：其他应用（默认折叠，搜索时自动展开匹配项）
        if (searching) {
            if (!matchOther.isEmpty()) {
                ui.heading(listContainer, I18n.f("其他应用（%d）", matchOther.size()), !matchPromoted.isEmpty());
                Card otherCard = ui.card(listContainer);
                for (int i = 0; i < matchOther.size(); i++) {
                    if (i > 0) addDivider(otherCard);
                    otherCard.addView(buildAppRow(matchOther.get(i), gen), new LayoutParams(-1, -2));
                }
            }
        } else if (!otherApps.isEmpty()) {
            ui.heading(listContainer, I18n.f("其他应用（%d）", otherApps.size()), true);
            Card otherCard = ui.card(listContainer);
            otherCard.addView(buildOtherToggleRow(), new LayoutParams(-1, -2));
            if (otherExpanded) {
                for (int i = 0; i < otherApps.size(); i++) {
                    addDivider(otherCard);
                    otherCard.addView(buildAppRow(otherApps.get(i), gen), new LayoutParams(-1, -2));
                }
            }
        }

        addFooter();
    }

    private void addFooter() {
        String note = customMode
                ? I18n.t("开启开关后即时生效；需在对应应用的「通知设置」中开启「显示实时活动」才会真正上岛。")
                : I18n.t("当前为「全部应用」模式，点按应用或「通知设置」即可前往系统开启「显示实时活动」。");
        ui.footer(listContainer, note);
    }

    private View buildOtherToggleRow() {
        SettingsActivity.PressRow row = ui.createPressRow();
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(58));
        row.setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout texts = new LinearLayout(ui);
        texts.setOrientation(VERTICAL);
        TextView title = ui.text(otherExpanded ? I18n.t("收起其他应用") : I18n.t("展开其他应用"), 15.5f, cTitle, false);
        title.setLineSpacing(dp(2), 1f);
        texts.addView(title);

        otherSummaryView = ui.text(otherToggleSummary(), 13f, cSummary, false);
        otherSummaryView.setLineSpacing(dp(2), 1f);
        otherSummaryView.setPadding(0, dp(3), 0, 0);
        texts.addView(otherSummaryView);
        row.addView(texts, new LayoutParams(0, -2, 1f));

        TextView action = ui.text(otherExpanded ? I18n.t("收起") : I18n.t("展开"), 13.5f, cAccent, true);
        LayoutParams al = new LayoutParams(-2, -2);
        al.setMarginStart(dp(12));
        row.addView(action, al);

        row.setOnClickListener(v -> {
            otherExpanded = !otherExpanded;
            renderLists();
        });
        return row;
    }

    private String otherToggleSummary() {
        int selInOther = 0;
        if (customMode) {
            for (AppItem item : otherApps) {
                if (selectedPkgs.contains(item.pkg)) selInOther++;
            }
        }
        if (selInOther > 0) {
            return otherExpanded
                    ? I18n.f("已选 %d 个 · 点击折叠", selInOther)
                    : I18n.f("已选 %d 个 · 点击展开", selInOther);
        }
        return otherExpanded ? I18n.t("点击折叠列表") : I18n.t("未声明实况通知权限，点击展开");
    }

    private View buildAppRow(AppItem item, int gen) {
        SettingsActivity.PressRow row = createAppRowBase(item, gen);

        // 一键直达系统「应用通知管理」
        TextView notifBtn = ui.text(I18n.t("通知设置"), 12.5f, cAccent, false);
        notifBtn.setTypeface(Typeface.create(Typeface.DEFAULT, 500, false));
        notifBtn.setSingleLine(true);
        notifBtn.setGravity(Gravity.CENTER);
        notifBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        notifBtn.setMinimumHeight(dp(30));
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(withAlpha(cAccent, dark ? 0x29 : 0x16));
        btnBg.setCornerRadius(dp(14));
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(14));
        notifBtn.setBackground(new RippleDrawable(
                ColorStateList.valueOf(withAlpha(cAccent, 0x26)), btnBg, mask));
        notifBtn.setOnClickListener(v -> openAppNotificationSettings(item.pkg));
        LayoutParams btnLp = new LayoutParams(-2, -2);
        btnLp.setMarginStart(dp(8));
        row.addView(notifBtn, btnLp);

        if (customMode) {
            SettingsActivity.Switch sw = ui.createSwitch();
            sw.setChecked(selectedPkgs.contains(item.pkg), false);
            LayoutParams swLp = new LayoutParams(-2, -2);
            swLp.setMarginStart(dp(10));
            row.addView(sw, swLp);
            row.setOnClickListener(v -> {
                if (togglePackage(IslandWhitelist.PROP_PKGS, item.pkg, sw)
                        && !item.promoted && otherSummaryView != null) {
                    otherSummaryView.setText(otherToggleSummary());
                }
            });
        } else {
            row.setOnClickListener(v -> openAppNotificationSettings(item.pkg));
        }

        return row;
    }

    private void openAppNotificationSettings(String pkg) {
        try {
            Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            intent.putExtra(Settings.EXTRA_APP_PACKAGE, pkg);
            intent.putExtra("app_package", pkg);
            try {
                ApplicationInfo ai = getAppInfo(ui.getPackageManager(), pkg);
                if (ai != null) intent.putExtra("app_uid", ai.uid);
            } catch (Throwable ignored) {
            }
            ui.startActivity(intent);
        } catch (Throwable t) {
            try {
                Intent fallback = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", pkg, null));
                ui.startActivity(fallback);
            } catch (Throwable t2) {
                ui.toast(I18n.t("无法打开应用通知设置"));
            }
        }
    }

    private static boolean hasPromotedPermission(String[] perms) {
        if (perms == null) return false;
        for (String perm : perms) {
            if (IslandWhitelist.PERM_PROMOTED.equals(perm)) return true;
        }
        return false;
    }

    private static List<PackageInfo> queryInstalledPackages(PackageManager pm) {
        if (Build.VERSION.SDK_INT >= 33) {
            return pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS));
        }
        return getInstalledPackagesLegacy(pm);
    }

    @SuppressWarnings("deprecation")
    private static List<PackageInfo> getInstalledPackagesLegacy(PackageManager pm) {
        return pm.getInstalledPackages(PackageManager.GET_PERMISSIONS);
    }

    private static ApplicationInfo getAppInfo(PackageManager pm, String pkg) throws PackageManager.NameNotFoundException {
        if (Build.VERSION.SDK_INT >= 33) {
            return pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0));
        }
        return getAppInfoLegacy(pm, pkg);
    }

    @SuppressWarnings("deprecation")
    private static ApplicationInfo getAppInfoLegacy(PackageManager pm, String pkg) throws PackageManager.NameNotFoundException {
        return pm.getApplicationInfo(pkg, 0);
    }
}
