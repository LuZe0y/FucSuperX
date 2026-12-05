package io.github.luze0y.fucsuperx;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.luze0y.fucsuperx.SettingsActivity.Card;
import io.github.luze0y.fucsuperx.SettingsActivity.Prop;

/**
 * 原子岛实况通知白名单应用管理子页。
 * 后台扫描已安装应用，置顶展示声明 POST_PROMOTED_NOTIFICATIONS 的应用，
 * 支持搜索、指定应用模式开关勾选，以及一键跳转系统「应用通知管理」开启「显示实时活动」。
 */
final class IslandWhitelistPage extends LinearLayout {
    private static final int ICON_CACHE_MAX = 128;

    private final SettingsActivity ui;
    private final boolean dark;
    private final boolean customMode;
    private final int cCard, cTitle, cSummary, cDivider, cAccent, cTrackOff;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService scanExecutor = Executors.newSingleThreadExecutor(r -> new Thread(r, "fsx-wl-scan"));
    private final ExecutorService iconExecutor = Executors.newSingleThreadExecutor(r -> new Thread(r, "fsx-wl-icon"));
    private final LruCache<String, Bitmap> iconCache = new LruCache<>(ICON_CACHE_MAX);
    private final AtomicInteger renderGen = new AtomicInteger();

    private final Set<String> selectedPkgs;
    private final List<AppItem> promotedApps = new ArrayList<>();
    private final List<AppItem> otherApps = new ArrayList<>();

    private final LinearLayout listContainer;
    private final EditText searchInput;
    private final View clearBtn;
    private final TextView selectedBanner;
    private TextView otherSummaryView;

    private String query;
    private boolean otherExpanded;
    private boolean loading = true;
    private volatile boolean destroyed;

    private final Runnable filterTask = this::renderLists;

    IslandWhitelistPage(SettingsActivity ui, boolean dark, int cCard, int cTitle, int cSummary,
                        int cDivider, int cAccent, int cTrackOff, String initialQuery, boolean initialOtherExpanded) {
        super(ui);
        this.ui = ui;
        this.dark = dark;
        this.cCard = cCard;
        this.cTitle = cTitle;
        this.cSummary = cSummary;
        this.cDivider = cDivider;
        this.cAccent = cAccent;
        this.cTrackOff = cTrackOff;
        this.query = initialQuery == null ? "" : initialQuery;
        this.otherExpanded = initialOtherExpanded;

        String mode = Prop.get(IslandWhitelist.PROP_MODE, "all").trim();
        this.customMode = "custom".equalsIgnoreCase(mode);
        this.selectedPkgs = parsePackages(Prop.get(IslandWhitelist.PROP_PKGS, ""));

        setOrientation(VERTICAL);

        // 搜索框
        LinearLayout searchBox = new LinearLayout(ui);
        searchBox.setOrientation(HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(dp(14), 0, dp(10), 0);
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setColor(cCard);
        searchBg.setCornerRadius(dp(14));
        searchBox.setBackground(searchBg);

        View searchIcon = new SearchGlyph(ui, cSummary);
        LayoutParams iconLp = new LayoutParams(dp(18), dp(18));
        iconLp.setMarginEnd(dp(10));
        searchBox.addView(searchIcon, iconLp);

        searchInput = new EditText(ui);
        searchInput.setHint(I18n.t("搜索应用名或包名"));
        searchInput.setSingleLine(true);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        searchInput.setTextColor(cTitle);
        searchInput.setHintTextColor(cSummary);
        searchInput.setHighlightColor(withAlpha(cAccent, 0x40));
        searchInput.setBackground(null);
        searchInput.setPadding(0, dp(11), 0, dp(11));
        try {
            GradientDrawable cur = new GradientDrawable();
            cur.setColor(cAccent);
            cur.setSize(dp(2), 0);
            searchInput.setTextCursorDrawable(cur);
        } catch (Throwable ignored) {
        }
        if (!this.query.isEmpty()) {
            searchInput.setText(this.query);
            searchInput.setSelection(this.query.length());
        }
        searchBox.addView(searchInput, new LayoutParams(0, -2, 1f));

        clearBtn = new ClearGlyph(ui, cSummary);
        clearBtn.setContentDescription(I18n.t("清除搜索"));
        clearBtn.setVisibility(this.query.isEmpty() ? GONE : VISIBLE);
        clearBtn.setOnClickListener(v -> {
            searchInput.setText("");
            searchInput.requestFocus();
        });
        searchBox.addView(clearBtn, new LayoutParams(dp(32), dp(32)));

        LayoutParams searchLp = new LayoutParams(-1, -2);
        searchLp.setMargins(dp(20), dp(4), dp(20), dp(4));
        addView(searchBox, searchLp);

        if (customMode) {
            selectedBanner = ui.text("", 13f, cSummary, false);
            selectedBanner.setPadding(dp(24), dp(6), dp(24), dp(2));
            addView(selectedBanner, new LayoutParams(-1, -2));
            updateSelectedBanner();
        } else {
            selectedBanner = null;
        }

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String next = s == null ? "" : s.toString();
                clearBtn.setVisibility(next.isEmpty() ? GONE : VISIBLE);
                if (next.equals(query)) return;
                query = next;
                if (!loading) {
                    mainHandler.removeCallbacks(filterTask);
                    mainHandler.postDelayed(filterTask, 90);
                }
            }
        });

        listContainer = new LinearLayout(ui);
        listContainer.setOrientation(VERTICAL);
        addView(listContainer, new LayoutParams(-1, -2));

        showLoading();
        startScan();
    }

    String currentQuery() {
        return query;
    }

    boolean isOtherExpanded() {
        return otherExpanded;
    }

    void destroy() {
        if (destroyed) return;
        destroyed = true;
        renderGen.incrementAndGet();
        mainHandler.removeCallbacksAndMessages(null);
        scanExecutor.shutdownNow();
        iconExecutor.shutdownNow();
        iconCache.evictAll();
    }

    @Override
    protected void onDetachedFromWindow() {
        destroy();
        super.onDetachedFromWindow();
    }

    private void showLoading() {
        listContainer.removeAllViews();
        Card c = ui.card(listContainer);
        LayoutParams clp = (LayoutParams) c.getLayoutParams();
        clp.topMargin = dp(10);
        c.setLayoutParams(clp);

        LinearLayout row = new LinearLayout(ui);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(16), dp(22), dp(16), dp(22));

        ProgressBar pb = new ProgressBar(ui, null, android.R.attr.progressBarStyleSmall);
        pb.setIndeterminate(true);
        pb.setIndeterminateTintList(ColorStateList.valueOf(cAccent));
        LayoutParams pbl = new LayoutParams(dp(20), dp(20));
        pbl.setMarginEnd(dp(10));
        row.addView(pb, pbl);

        TextView tv = ui.text(I18n.t("正在扫描已安装应用…"), 14.5f, cSummary, false);
        row.addView(tv);
        c.addView(row, new LayoutParams(-1, -2));
    }

    private void startScan() {
        final PackageManager pm = ui.getApplicationContext().getPackageManager();
        final Set<String> selectedSnapshot = new HashSet<>(selectedPkgs);
        final Locale sortLocale = I18n.locale();
        scanExecutor.execute(() -> {
            List<AppItem> promoted = new ArrayList<>();
            List<AppItem> others = new ArrayList<>();
            try {
                Set<String> launcherPkgs = queryLauncherPackages(pm);
                List<PackageInfo> packages = queryInstalledPackages(pm);
                if (packages != null) {
                    for (PackageInfo pi : packages) {
                        if (destroyed || Thread.currentThread().isInterrupted()) return;
                        String pkg = pi.packageName;
                        ApplicationInfo ai = pi.applicationInfo;
                        if (pkg == null || pkg.isEmpty() || ai == null) continue;
                        if (IslandWhitelist.isIgnoredSystemPkg(pkg)) continue;

                        boolean hasPromoted = hasPromotedPermission(pi.requestedPermissions);
                        boolean hasLauncher = launcherPkgs.contains(pkg);
                        boolean isSystem = (ai.flags & (ApplicationInfo.FLAG_SYSTEM
                                | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
                        if (!hasPromoted && isSystem && !hasLauncher && !selectedSnapshot.contains(pkg)) {
                            continue;
                        }

                        CharSequence rawLabel = null;
                        try {
                            rawLabel = ai.loadLabel(pm);
                        } catch (Throwable ignored) {
                        }
                        String label = rawLabel == null ? "" : rawLabel.toString().trim();
                        if (label.isEmpty()) label = pkg;
                        AppItem item = new AppItem(pkg, label, hasPromoted);
                        if (hasPromoted) promoted.add(item);
                        else others.add(item);
                    }
                }
                Collator collator = Collator.getInstance(sortLocale);
                collator.setStrength(Collator.PRIMARY);
                Comparator<AppItem> cmp = (a, b) -> {
                    int r = collator.compare(a.label, b.label);
                    return r != 0 ? r : a.pkg.compareTo(b.pkg);
                };
                Collections.sort(promoted, cmp);
                Collections.sort(others, cmp);
            } catch (Throwable ignored) {
            }

            if (destroyed) return;
            mainHandler.post(() -> {
                if (destroyed || ui.isFinishing() || ui.isDestroyed()) return;
                promotedApps.clear();
                promotedApps.addAll(promoted);
                otherApps.clear();
                otherApps.addAll(others);
                loading = false;
                renderLists();
            });
        });
    }

    private void renderLists() {
        if (destroyed || ui.isFinishing() || ui.isDestroyed()) return;
        int gen = renderGen.incrementAndGet();
        listContainer.removeAllViews();
        otherSummaryView = null;

        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        boolean searching = !q.isEmpty();

        List<AppItem> matchPromoted = filter(promotedApps, q);
        List<AppItem> matchOther = filter(otherApps, q);

        if (searching && matchPromoted.isEmpty() && matchOther.isEmpty()) {
            Card emptyCard = ui.card(listContainer);
            LayoutParams clp = (LayoutParams) emptyCard.getLayoutParams();
            clp.topMargin = dp(10);
            emptyCard.setLayoutParams(clp);
            TextView tv = ui.text(I18n.t("未找到匹配的应用"), 14.5f, cSummary, false);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(16), dp(22), dp(16), dp(22));
            emptyCard.addView(tv, new LayoutParams(-1, -2));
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
        SettingsActivity.PressRow row = ui.createPressRow();
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(64));
        row.setPadding(dp(14), dp(10), dp(14), dp(10));

        ImageView icon = new ImageView(ui);
        icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable placeholder = new GradientDrawable();
        placeholder.setColor(cTrackOff);
        placeholder.setCornerRadius(dp(9));
        icon.setBackground(placeholder);
        icon.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(9));
            }
        });
        icon.setClipToOutline(true);
        icon.setTag(item.pkg);
        LayoutParams iconLp = new LayoutParams(dp(36), dp(36));
        iconLp.setMarginEnd(dp(12));
        row.addView(icon, iconLp);
        bindIcon(icon, item.pkg, gen);

        LinearLayout texts = new LinearLayout(ui);
        texts.setOrientation(VERTICAL);
        TextView name = ui.text(item.label, 15.5f, cTitle, false);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(name);

        TextView pkgTv = ui.text(item.pkg, 12f, cSummary, false);
        pkgTv.setSingleLine(true);
        pkgTv.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams pkgLp = new LayoutParams(-1, -2);
        pkgLp.topMargin = dp(2);
        texts.addView(pkgTv, pkgLp);
        row.addView(texts, new LayoutParams(0, -2, 1f));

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
                boolean next = !sw.checked;
                sw.setChecked(next, true);
                if (next) selectedPkgs.add(item.pkg);
                else selectedPkgs.remove(item.pkg);
                if (!Prop.setRaw(IslandWhitelist.PROP_PKGS, joinPackages(selectedPkgs))) {
                    if (next) selectedPkgs.remove(item.pkg);
                    else selectedPkgs.add(item.pkg);
                    sw.setChecked(!next, true);
                    ui.toast(I18n.t(SettingsActivity.WRITE_FAIL));
                    return;
                }
                updateSelectedBanner();
                if (!item.promoted && otherSummaryView != null) {
                    otherSummaryView.setText(otherToggleSummary());
                }
            });
        } else {
            row.setOnClickListener(v -> openAppNotificationSettings(item.pkg));
        }

        return row;
    }

    private void bindIcon(ImageView target, String pkg, int gen) {
        Bitmap cached = iconCache.get(pkg);
        if (cached != null) {
            target.setImageBitmap(cached);
            target.setBackground(null);
            return;
        }
        final int sizePx = Math.max(1, dp(36));
        final PackageManager pm = ui.getApplicationContext().getPackageManager();
        iconExecutor.execute(() -> {
            if (destroyed || renderGen.get() != gen) return;
            Bitmap bmp = iconCache.get(pkg);
            if (bmp == null) {
                try {
                    Drawable d = pm.getApplicationIcon(pkg);
                    bmp = renderBitmap(d, sizePx);
                    if (bmp != null) iconCache.put(pkg, bmp);
                } catch (Throwable ignored) {
                }
            }
            if (bmp == null || destroyed || renderGen.get() != gen) return;
            final Bitmap ready = bmp;
            mainHandler.post(() -> {
                if (destroyed || renderGen.get() != gen || ui.isFinishing() || ui.isDestroyed()) return;
                if (pkg.equals(target.getTag())) {
                    target.setImageBitmap(ready);
                    target.setBackground(null);
                }
            });
        });
    }

    private static Bitmap renderBitmap(Drawable d, int sizePx) {
        if (d == null) return null;
        Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        d.setBounds(0, 0, sizePx, sizePx);
        d.draw(canvas);
        return bmp;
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

    private void updateSelectedBanner() {
        if (selectedBanner != null) {
            selectedBanner.setText(I18n.f("已选 %d 个应用", selectedPkgs.size()));
        }
    }

    private void addDivider(Card card) {
        View d = new View(ui);
        d.setBackgroundColor(cDivider);
        LayoutParams lp = new LayoutParams(-1, Math.max(1, dp(0.5f)));
        lp.leftMargin = lp.rightMargin = dp(14);
        card.addView(d, lp);
    }

    private int dp(float v) {
        return ui.dp(v);
    }

    private static int withAlpha(int c, int a) {
        return (c & 0x00FFFFFF) | (a << 24);
    }

    private static boolean hasPromotedPermission(String[] perms) {
        if (perms == null) return false;
        for (String perm : perms) {
            if (IslandWhitelist.PERM_PROMOTED.equals(perm)) return true;
        }
        return false;
    }

    private static List<AppItem> filter(List<AppItem> src, String q) {
        if (q.isEmpty()) return src;
        List<AppItem> out = new ArrayList<>();
        for (AppItem item : src) {
            if (item.labelLower.contains(q) || item.pkgLower.contains(q)) {
                out.add(item);
            }
        }
        return out;
    }

    static Set<String> parsePackages(String raw) {
        Set<String> set = new LinkedHashSet<>();
        if (raw == null || raw.isEmpty()) return set;
        for (String part : raw.split(",")) {
            String p = part.trim();
            if (!IslandWhitelist.isIgnoredSystemPkg(p)) set.add(p);
        }
        return set;
    }

    static String joinPackages(Collection<String> pkgs) {
        if (pkgs == null || pkgs.isEmpty()) return "";
        TreeSet<String> sorted = new TreeSet<>();
        for (String p : pkgs) {
            if (p != null) {
                String t = p.trim();
                if (!t.isEmpty()) sorted.add(t);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String p : sorted) {
            if (sb.length() > 0) sb.append(',');
            sb.append(p);
        }
        return sb.toString();
    }

    private static Set<String> queryLauncherPackages(PackageManager pm) {
        Set<String> set = new HashSet<>();
        Intent main = new Intent(Intent.ACTION_MAIN);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> list;
        if (Build.VERSION.SDK_INT >= 33) {
            list = pm.queryIntentActivities(main, PackageManager.ResolveInfoFlags.of(0));
        } else {
            list = queryIntentActivitiesLegacy(pm, main);
        }
        if (list != null) {
            for (ResolveInfo ri : list) {
                if (ri.activityInfo != null && ri.activityInfo.packageName != null) {
                    set.add(ri.activityInfo.packageName);
                }
            }
        }
        return set;
    }

    @SuppressWarnings("deprecation")
    private static List<ResolveInfo> queryIntentActivitiesLegacy(PackageManager pm, Intent intent) {
        return pm.queryIntentActivities(intent, 0);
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

    private static final class AppItem {
        final String pkg;
        final String label;
        final String pkgLower;
        final String labelLower;
        final boolean promoted;

        AppItem(String pkg, String label, boolean promoted) {
            this.pkg = pkg;
            this.label = label;
            this.pkgLower = pkg.toLowerCase(Locale.ROOT);
            this.labelLower = label.toLowerCase(Locale.ROOT);
            this.promoted = promoted;
        }
    }

    private final class SearchGlyph extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        SearchGlyph(SettingsActivity ctx, int color) {
            super(ctx);
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.6f));
            p.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float r = Math.min(w, h) * 0.31f;
            float cx = w * 0.43f, cy = h * 0.43f;
            c.drawCircle(cx, cy, r, p);
            float off = r * 0.72f;
            c.drawLine(cx + off, cy + off, w * 0.88f, h * 0.88f, p);
        }
    }

    private final class ClearGlyph extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        ClearGlyph(SettingsActivity ctx, int color) {
            super(ctx);
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.7f));
            p.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, r = dp(4.5f);
            c.drawLine(cx - r, cy - r, cx + r, cy + r, p);
            c.drawLine(cx + r, cy - r, cx - r, cy + r, p);
        }
    }
}
