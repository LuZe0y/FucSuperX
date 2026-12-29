package io.github.luze0y.fucsuperx;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.view.View;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.github.luze0y.fucsuperx.SettingsActivity.Card;
import io.github.luze0y.fucsuperx.SettingsActivity.Prop;

/**
 * 「普通通知上岛」和「防烧屏」共用的指定应用选择子页。
 * 后台扫描已安装应用，已勾选应用置顶展示，支持实时搜索与即时写入配置。
 */
final class IslandNoticeAppsPage extends IslandAppPickerPage {
    private final List<AppItem> allApps = new ArrayList<>();
    private final boolean burnIn;

    IslandNoticeAppsPage(SettingsActivity ui, int cCard, int cTitle, int cSummary,
                         int cDivider, int cAccent, int cTrackOff, String initialQuery, boolean burnIn) {
        super(ui, cCard, cTitle, cSummary, cDivider, cAccent, cTrackOff, initialQuery,
                true, burnIn ? "fsx-burn-in" : "fsx-noti",
                burnIn ? IslandAppPickerPage.parsePackages(Prop.get(SbBurnIn.PROP_PKGS, ""), null)
                        : parsePackages(Prop.get(IslandNoticeConfig.PROP_PKGS, "")));
        this.burnIn = burnIn;
        startLoading();
    }

    static Set<String> parsePackages(String raw) {
        return IslandAppPickerPage.parsePackages(raw, IslandNoticeConfig::isIgnoredSystemPkg);
    }

    @Override
    protected void updateSelectedBanner() {
        if (selectedBanner != null) {
            int count = selectedPkgs.size();
            selectedBanner.setText(count == 0 ? I18n.t("未选择应用") : I18n.f("已选 %d 个应用", count));
        }
    }

    @Override
    protected List<AppItem> scanApps(PackageManager pm, Set<String> selectedSnapshot, Locale sortLocale) {
        List<AppItem> scanned = new ArrayList<>();
        Set<String> launcherPkgs = queryLauncherPackages(pm);
        List<ApplicationInfo> apps = queryInstalledApplications(pm);
        if (apps != null) {
            for (ApplicationInfo ai : apps) {
                if (destroyed || Thread.currentThread().isInterrupted()) return Collections.emptyList();
                String pkg = ai == null ? null : ai.packageName;
                if (pkg == null || pkg.isEmpty()) continue;
                if (!burnIn && IslandNoticeConfig.isIgnoredSystemPkg(pkg)) continue;

                boolean hasLauncher = launcherPkgs.contains(pkg);
                if (isSystemApp(ai) && !hasLauncher && !selectedSnapshot.contains(pkg)) {
                    continue;
                }
                scanned.add(new AppItem(pkg, loadAppLabel(pm, ai, pkg), false));
            }
        }
        Collections.sort(scanned, labelComparator(sortLocale));
        return scanned;
    }

    @Override
    protected void onAppsLoaded(List<AppItem> apps) {
        allApps.clear();
        allApps.addAll(apps);
    }

    @Override
    protected void onRenderLists(String q, boolean searching, int gen) {
        List<AppItem> pinned = new ArrayList<>();
        List<AppItem> rest = new ArrayList<>();
        for (AppItem item : allApps) {
            if (searching && !item.labelLower.contains(q) && !item.pkgLower.contains(q)) {
                continue;
            }
            if (selectedPkgs.contains(item.pkg)) pinned.add(item);
            else rest.add(item);
        }

        int total = pinned.size() + rest.size();
        if (total == 0) {
            showEmptyCard(searching ? I18n.t("未找到匹配的应用") : I18n.t("未找到可用的应用"));
            addFooter();
            return;
        }

        List<AppItem> ordered = new ArrayList<>(total);
        ordered.addAll(pinned);
        ordered.addAll(rest);

        ui.heading(listContainer, I18n.f("应用列表（%d）", ordered.size()), false);
        Card card = ui.card(listContainer);
        for (int i = 0; i < ordered.size(); i++) {
            if (i > 0) addDivider(card);
            card.addView(buildAppRow(ordered.get(i), gen), new LayoutParams(-1, -2));
        }

        addFooter();
    }

    private void addFooter() {
        ui.footer(listContainer, burnIn
                ? I18n.t("选择后即时生效。未选应用沿用系统默认的防烧屏策略。")
                : I18n.t("勾选后即时生效；仅在「指定应用」模式下生效，自动排除常驻与实况通知。"));
    }

    private View buildAppRow(AppItem item, int gen) {
        SettingsActivity.PressRow row = createAppRowBase(item, gen);
        SettingsActivity.Switch sw = ui.createSwitch();
        sw.setChecked(selectedPkgs.contains(item.pkg), false);
        LayoutParams swLp = new LayoutParams(-2, -2);
        swLp.setMarginStart(dp(12));
        row.addView(sw, swLp);
        String key = burnIn ? SbBurnIn.PROP_PKGS : IslandNoticeConfig.PROP_PKGS;
        row.setOnClickListener(v -> togglePackage(key, item.pkg, sw));
        return row;
    }

    private static List<ApplicationInfo> queryInstalledApplications(PackageManager pm) {
        if (Build.VERSION.SDK_INT >= 33) {
            return pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0));
        }
        return getInstalledApplicationsLegacy(pm);
    }

    @SuppressWarnings("deprecation")
    private static List<ApplicationInfo> getInstalledApplicationsLegacy(PackageManager pm) {
        return pm.getInstalledApplications(0);
    }
}
