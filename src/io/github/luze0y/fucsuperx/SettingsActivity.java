package io.github.luze0y.fucsuperx;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.lang.reflect.Method;

/**
 * FucSuperX 模块界面，按 OriginOS 7 设置二级页（如 WLAN）的实测尺寸复刻（纯代码，无 AndroidX）。
 * 顶栏：状态栏 + 64dp，38dp 圆形返回键，标题 x=68dp；顶栏使用与 VToolbar 相同的系统玻璃材质
 * （setMaterial + setMaterialCustomized + setMaterialGradientAdd 底部渐隐），失败时回退为渐变底色。
 * 卡片：左右 20dp、圆角 14dp、行内边距 14dp、单行 52dp / 双行 68dp，按压高亮带过渡动画。
 */
public class SettingsActivity extends Activity {
    private static final String TAG = "FucSuperX";
    private static final int PICK_NC_BACKGROUND = 0x4e42;
    private static final PathInterpolator EASE_DOWN = new PathInterpolator(0.25f, 0.1f, 0.25f, 1f);
    private static final PathInterpolator EASE_UP = new PathInterpolator(0.33f, 0f, 0.67f, 1f);
    private static final PathInterpolator EASE_SWITCH = new PathInterpolator(0.2f, 0f, 0.1f, 1f);

    static final String EXTRA_PAGE = "page", PAGE_ISLAND = "island", PAGE_ISLAND_WL = "island_wl",
            PAGE_ISLAND_NOTI = "island_noti", PAGE_SYSGLASS = "sysglass", PAGE_NC = "nc", PAGE_SB = "sb",
            PAGE_RECENTS = "recents", PAGE_COPY = "copy";
    private boolean dark, island, islandWl, islandNoti, sysglass, nc, sb, recents, copy;
    private int cBg, cCard, cTitle, cSummary, cHeading, cDivider, cAccent, cDanger, cTrackOff, cRingOff, cPress, cChevron, cCircle, cIcon;

    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable prefsBoundCb = () -> mainHandler.post(this::onPrefsBound);
    private final Runnable buildOnceTask = this::buildOnce;

    private FrameLayout frame;
    private LinearLayout root;
    private ScrollView scroll;
    private SettingsStatusBarController.HeaderLayout bar;
    private View backBtn;
    private SettingsStatusBarController statusBarProtection;
    private StatusBarPage statusBarPage;
    private IslandPage islandPage;
    private IslandWhitelistPage islandWhitelistPage;
    private IslandNoticeAppsPage islandNoticeAppsPage;
    private boolean islandFineExpanded;
    private String wlQuery = "";
    private boolean wlOtherExpanded;
    private String notiQuery = "";
    private boolean importingBackground;

    private void palette() {
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            cBg = 0xFF000000; cCard = 0xFF1C1C1E; cTitle = 0xF2FFFFFF; cSummary = 0x80FFFFFF;
            cHeading = 0x80FFFFFF; cDivider = 0x1AFFFFFF; cAccent = 0xFF4A86FF; cDanger = 0xFFFF6961;
            cTrackOff = 0x29FFFFFF; cRingOff = 0x4DFFFFFF; cPress = 0x1AFFFFFF; cChevron = 0x59FFFFFF;
            cCircle = 0xFF2C2C2E; cIcon = 0xF2FFFFFF;
        } else {
            cBg = 0xFFF3F3F5; cCard = 0xFFFFFFFF; cTitle = 0xFF000000; cSummary = 0x80000000;
            cHeading = 0x80000000; cDivider = 0x14000000; cAccent = 0xFF2A70F6; cDanger = 0xFFE53935;
            cTrackOff = 0x14000000; cRingOff = 0x33000000; cPress = 0x0F000000; cChevron = 0x4D000000;
            cCircle = 0xFFF8F8FA; cIcon = 0xFF000000;
        }
    }

    private void applyThemeChrome() {
        palette();
        Window w = getWindow();
        if (w == null) return;
        w.getDecorView().setBackgroundColor(cBg);
        WindowInsetsController ic = w.getInsetsController();
        if (ic != null) {
            int light = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            ic.setSystemBarsAppearance(dark ? 0 : light, light);
        }
        if (statusBarProtection != null) statusBarProtection.setTheme(dark);
    }

    private boolean isMainPage() {
        return !island && !islandWl && !islandNoti && !sysglass && !nc && !sb && !recents && !copy;
    }

    @Override
    protected void onCreate(Bundle b) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(b);
        Intent intent = getIntent();
        String page = intent == null ? null : intent.getStringExtra(EXTRA_PAGE);
        island = PAGE_ISLAND.equals(page);
        islandWl = PAGE_ISLAND_WL.equals(page);
        islandNoti = PAGE_ISLAND_NOTI.equals(page);
        sysglass = PAGE_SYSGLASS.equals(page);
        nc = PAGE_NC.equals(page);
        sb = PAGE_SB.equals(page);
        recents = PAGE_RECENTS.equals(page);
        copy = PAGE_COPY.equals(page);
        Window w = getWindow();
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        w.setDecorFitsSystemWindows(false);
        w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        statusBarProtection = new SettingsStatusBarController(this, () -> !openDialogs.isEmpty());
        applyThemeChrome();
        syncLanguage();
        // 等 LSPosed 服务绑定后再构建（读到远程偏好里的值）；800ms 内未绑定则显示激活指引，绑定后自动重建
        Prop.addListener(prefsBoundCb);
        mainHandler.postDelayed(buildOnceTask, 800);
    }

    private android.content.SharedPreferences langPrefs() {
        return getSharedPreferences("ui_prefs", MODE_PRIVATE);
    }

    private static String normalizeLang(String code) {
        if (code == null) return I18n.LANG_AUTO;
        String norm = code.trim().toLowerCase(java.util.Locale.ROOT);
        if (I18n.LANG_ZH.equals(norm)) return I18n.LANG_ZH;
        if (I18n.LANG_EN.equals(norm)) return I18n.LANG_EN;
        return I18n.LANG_AUTO;
    }

    private void syncLanguage() {
        String rawLocal = langPrefs().getString("lang", I18n.LANG_AUTO);
        String local = normalizeLang(rawLocal);
        if (rawLocal == null || !local.equals(rawLocal)) {
            langPrefs().edit().putString("lang", local).apply();
        }
        String lang;
        if (Prop.remote()) {
            if (Prop.has(I18n.PROP_LANG)) {
                String rawRemote = Prop.raw(I18n.PROP_LANG, I18n.LANG_AUTO);
                lang = normalizeLang(rawRemote);
                if (!lang.equals(rawRemote == null ? "" : rawRemote.trim())) {
                    final String clean = lang;
                    Prop.edit(e -> e.putString("ui_lang", clean));
                }
                if (!lang.equals(local)) langPrefs().edit().putString("lang", lang).apply();
            } else {
                lang = local;
                if (!lang.isEmpty()) {
                    final String push = lang;
                    Prop.edit(e -> e.putString("ui_lang", push));
                }
            }
        } else {
            lang = local;
        }
        I18n.setOverride(lang);
    }

    private void saveLanguage(String code) {
        String normalized = normalizeLang(code);
        langPrefs().edit().putString("lang", normalized).apply();
        if (Prop.remote()) {
            Prop.edit(e -> e.putString("ui_lang", normalized));
        }
        I18n.setOverride(normalized);
        rebuild();
    }

    private void addLanguageRow(Card c) {
        String[] codes = {I18n.LANG_AUTO, I18n.LANG_ZH, I18n.LANG_EN};
        String[] labels = {I18n.t("跟随系统"), I18n.t("简体中文"), "English"};
        int sel = Math.max(0, indexOf(codes, I18n.getOverride()));
        TextView val = valueText();
        val.setText(labels[sel]);
        c.row(I18n.t("语言"), null, withChevron(val), v -> new DialogBuilder()
                .setTitle(I18n.t("语言"))
                .setSingleChoiceItems(labels, sel, (dlg, which) -> {
                    dlg.dismiss();
                    if (which != sel) saveLanguage(codes[which]);
                })
                .setNegativeButton(I18n.t("取消"), null)
                .show());
    }

    private boolean built, builtRemote;

    /** 800ms 内没等到 LSPosed 服务时先显示激活指引；之后服务绑定（如框架启动较慢）再按真实设置重建一次。 */
    private void onPrefsBound() {
        if (isFinishing() || isDestroyed()) return;
        syncLanguage();
        if (!built) {
            mainHandler.removeCallbacks(buildOnceTask);
            buildOnce();
            return;
        }
        if (builtRemote || !Prop.remote()) return;
        builtRemote = true;
        Log.i(TAG, "module UI rebuilt with remote prefs");
        rebuild();
    }

    private void buildOnce() {
        if (built || isFinishing() || isDestroyed()) return;
        built = true;
        builtRemote = Prop.remote();
        syncLanguage();
        Log.i(TAG, "module UI mode=" + (Prop.remote() ? "remote-prefs" : "inactive"));
        build();
        maybeAutoCheck();
    }

    /** 从其他页面返回（如在「抄作业」里切换了开关）时按最新配置重建。 */
    @Override
    protected void onRestart() {
        super.onRestart();
        if (built && !importingBackground && !isFinishing() && !isDestroyed()) {
            boolean prevDark = dark;
            int prevLang = I18n.lang();
            applyThemeChrome();
            syncLanguage();
            if (islandWl && islandWhitelistPage != null && prevDark == dark && prevLang == I18n.lang()) {
                return;
            }
            if (islandNoti && islandNoticeAppsPage != null && prevDark == dark && prevLang == I18n.lang()) {
                return;
            }
            rebuild();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (statusBarProtection != null) statusBarProtection.setResumed(true);
    }

    @Override
    protected void onPause() {
        if (statusBarProtection != null) statusBarProtection.setResumed(false);
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (statusBarProtection != null) statusBarProtection.setFocused(hasFocus);
    }

    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        if (statusBarProtection != null) statusBarProtection.interact();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (statusBarProtection != null) statusBarProtection.onTouch(event.getActionMasked());
        return super.dispatchTouchEvent(event);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyThemeChrome();
        syncLanguage();
        if (built && !isFinishing() && !isDestroyed()) rebuild();
    }

    private void rebuild() {
        int y = scroll == null ? 0 : scroll.getScrollY();
        build();
        if (scroll != null) {
            ScrollView target = scroll;
            target.post(() -> target.scrollTo(0, y));
        }
    }

    boolean setSetting(String key, String value) {
        if (!Prop.set(key, value)) return false;
        if (statusBarPage != null && key.startsWith("persist.land.sb_")) statusBarPage.refresh();
        return true;
    }

    boolean flag(String key, String def) {
        return !"0".equals(Prop.get(key, def).trim());
    }

    @Override
    protected void onDestroy() {
        if (statusBarProtection != null) statusBarProtection.destroy();
        Prop.removeListener(prefsBoundCb);
        mainHandler.removeCallbacksAndMessages(null);
        if (islandWhitelistPage != null) {
            islandWhitelistPage.destroy();
            islandWhitelistPage = null;
        }
        if (islandNoticeAppsPage != null) {
            islandNoticeAppsPage.destroy();
            islandNoticeAppsPage = null;
        }
        for (int i = openDialogs.size() - 1; i >= 0; i--) openDialogs.get(i).destroyImmediate();
        openDialogs.clear();
        if (installRx != null) {
            try {
                unregisterReceiver(installRx);
            } catch (Throwable ignored) {
            }
            installRx = null;
        }
        super.onDestroy();
    }

    private void build() {
        statusBarPage = null;
        if (islandPage != null) {
            islandFineExpanded = islandPage.isFineExpanded();
            islandPage = null;
        }
        if (islandWhitelistPage != null) {
            wlQuery = islandWhitelistPage.currentQuery();
            wlOtherExpanded = islandWhitelistPage.isOtherExpanded();
            islandWhitelistPage.destroy();
            islandWhitelistPage = null;
        }
        if (islandNoticeAppsPage != null) {
            notiQuery = islandNoticeAppsPage.currentQuery();
            islandNoticeAppsPage.destroy();
            islandNoticeAppsPage = null;
        }
        frame = new FrameLayout(this);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> statusBarProtection.onScroll(y));
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(root);
        frame.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        buildBar();
        statusBarProtection.attach(frame, bar);
        FrameLayout barRef = bar;
        LinearLayout rootRef = root;
        frame.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets s = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int top = in.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout()).top;
            statusBarProtection.onInsets(in, top);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) barRef.getLayoutParams();
            lp.height = top + dp(64);
            barRef.setLayoutParams(lp);
            barRef.setPadding(0, top, 0, 0);
            rootRef.setPadding(0, top + dp(64) + dp(8), 0, s.bottom + dp(28));
            return WindowInsets.CONSUMED;
        });
        setContentView(frame);

        if (!Prop.remote()) buildInactive();
        else if (island) buildIsland();
        else if (islandWl) buildIslandWl();
        else if (islandNoti) buildIslandNoti();
        else if (sysglass) buildSysGlass();
        else if (nc) buildNc();
        else if (sb) buildSb();
        else if (recents) buildRecents();
        else if (copy) buildCopy();
        else buildMain();
    }

    /** 首页：各功能入口 + 系统设置 + 关于。 */
    private void buildMain() {
        heading(I18n.t("功能"), false);
        Card c = card();
        c.link(I18n.t("原子岛"), I18n.t("液态玻璃、通知上岛与实况白名单"), () ->
                startActivity(new Intent(this, SettingsActivity.class).putExtra(EXTRA_PAGE, PAGE_ISLAND)));
        c.link(I18n.t("系统液态玻璃"), I18n.t("通知、控制中心与锁屏材质"), () ->
                startActivity(new Intent(this, SettingsActivity.class).putExtra(EXTRA_PAGE, PAGE_SYSGLASS)));
        c.link(I18n.t("通知中心"), I18n.t("背景、大号时钟、文字玻璃与横屏"), () ->
                startActivity(new Intent(this, SettingsActivity.class).putExtra(EXTRA_PAGE, PAGE_NC)));
        c.link(I18n.t("状态栏"), I18n.t("图标样式、读数与玻璃背景"), () ->
                startActivity(new Intent(this, SettingsActivity.class).putExtra(EXTRA_PAGE, PAGE_SB)));
        c.link(I18n.t("多任务"), I18n.t("卡片圆角与清除栏"), () ->
                startActivity(new Intent(this, SettingsActivity.class).putExtra(EXTRA_PAGE, PAGE_RECENTS)));
        c.link(I18n.t("抄作业"), I18n.t("分享码导入导出与本地备份"), () ->
                startActivity(new Intent(this, SettingsActivity.class).putExtra(EXTRA_PAGE, PAGE_COPY)));

        heading(I18n.t("系统"), true);
        c = card();
        c.toggle(I18n.t("禁止检查更新"), I18n.t("拦截系统更新检测与红点，升级前请先关闭"),
                () -> "1".equals(Prop.get(K_NO_AUTOCHECK, "0").trim()), on -> {
                    if (!Prop.set(K_NO_AUTOCHECK, on ? "1" : "0")) return false;
                    if (on) ensureUpdaterScope();
                    return true;
                });
        c.toggle(I18n.t("设置首页入口"), I18n.t("在系统设置顶部显示入口"), "persist.land.settings_entry", "1");
        addLanguageRow(c);
        c.link(I18n.t("重启系统界面"), I18n.t("模块更新后需重启一次生效（需要 root）"), this::confirmRestartSysui);
        buildAbout();
        footer(I18n.t("参数修改即时生效，无需 root（重启系统界面除外）。"));
    }

    /** 多任务二级页：沿用上一版配置键，保留用户已经保存的开关与圆角值。 */
    private void buildRecents() {
        heading(I18n.t("多任务"), false);
        Card c = card();
        c.toggle(I18n.t("隐藏清除栏"), I18n.t("隐藏多任务界面底部的清除栏"), RecentsConfig.HIDE_CLEAR, "1");
        final Card[] cornerRef = new Card[1];
        c.toggle(I18n.t("卡片大圆角"), I18n.t("自定义多任务卡片与缩略图的圆角"), RecentsConfig.CORNER_ON, "1",
                enabled -> {
                    if (cornerRef[0] != null) cornerRef[0].setVisibility(enabled ? View.VISIBLE : View.GONE);
                });
        Card corner = c.group();
        cornerRef[0] = corner;
        TextView cornerMode = valueText();
        cornerMode.setText(I18n.t("自定义"));
        corner.row(I18n.t("卡片圆角方式"), null, cornerMode, null);
        Card customCorner = corner.group();
        customCorner.setPadding(dp(14), 0, 0, 0);
        customCorner.slider(I18n.t("卡片圆角大小"), I18n.t("范围 0–80dp，默认 34dp"),
                RecentsConfig.CORNER_RADIUS, String.valueOf(RecentsConfig.DEFAULT_RADIUS),
                0f, RecentsConfig.MAX_RADIUS, 1f, false, 0, "dp");
        corner.setVisibility(flag(RecentsConfig.CORNER_ON, "1") ? View.VISIBLE : View.GONE);
        footer(I18n.t("点按滑块右侧数值可恢复默认，修改即时生效。"));
    }

    /** 重启系统界面前确认：状态栏、通知中心等会短暂消失。 */
    private void confirmRestartSysui() {
        new DialogBuilder()
                .setTitle(I18n.t("重启系统界面"))
                .setMessage(I18n.t("状态栏与通知中心将短暂重载，不影响正在运行的通话和应用。"))
                .setNegativeButton(I18n.t("取消"), null)
                .setPositiveButton(I18n.t("重启"), (d, w) -> restartSysui())
                .show();
    }

    /**
     * 经 su 结束 SystemUI 进程，由系统自动拉起；失败原因分别提示，避免把命令错误误报为授权丢失。
     */
    private void restartSysui() {
        new Thread(() -> {
            int r;
            Process p = null;
            try {
                p = Runtime.getRuntime().exec(new String[]{"su", "-c",
                        "[ \"$(id -u)\" = 0 ] || exit 13; P=$(pidof com.android.systemui) || exit 14; kill -9 $P"});
                if (p.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) r = p.exitValue();
                else {
                    p.destroyForcibly();
                    r = -1; // root 管理器没有在等待期限内返回
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                r = -3;
            } catch (java.io.IOException | SecurityException e) {
                r = -2; // su 无法启动，不能据此判断管理器是否清除了授权
            } finally {
                if (p != null) p.destroy();
            }
            final int code = r;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                switch (SysuiRestartResult.fromExitCode(code)) {
                    case SUCCESS -> { } // 成功时系统界面正在重启，toast 显示不出来
                    case ROOT_REQUIRED -> rootDenied();
                    case PROCESS_NOT_FOUND -> toast(I18n.t("未找到系统界面进程"));
                    case TIMEOUT -> toast(I18n.t("等待 root 命令超时，未能确认授权结果，请重试。"));
                    case SU_UNAVAILABLE -> toast(I18n.t("无法启动 su，请确认 root 管理器已安装。"));
                    case INTERRUPTED -> toast(I18n.t("等待 root 命令时被中断，未能确认重启结果。"));
                    case COMMAND_FAILED -> toast(I18n.f("系统界面重启命令失败（退出码 %d），请在 root 管理器中检查授权。", code));
                }
            });
        }, "restart-sysui").start();
    }

    private void rootDenied() {
        new DialogBuilder()
                .setTitle(I18n.t("需要 root 权限"))
                .setMessage(I18n.t("请在 root 管理器中为 FucSuperX 授予超级用户权限后重试。"))
                .setNegativeButton(I18n.t("知道了"), null)
                .setPositiveButton(I18n.t("重试"), (d, w) -> restartSysui())
                .show();
    }

    private void buildIsland() {
        boolean hasPack = copyBanner("island");
        islandPage = new IslandPage(this, cAccent, hasPack, islandFineExpanded);
        root.addView(islandPage, new LinearLayout.LayoutParams(-1, -2));
    }

    private void buildIslandWl() {
        islandWhitelistPage = new IslandWhitelistPage(this, dark, cCard, cTitle, cSummary, cDivider, cAccent, cTrackOff,
                wlQuery, wlOtherExpanded);
        root.addView(islandWhitelistPage, new LinearLayout.LayoutParams(-1, -2));
    }

    private void buildIslandNoti() {
        islandNoticeAppsPage = new IslandNoticeAppsPage(this, cCard, cTitle, cSummary, cDivider, cAccent, cTrackOff,
                notiQuery);
        root.addView(islandNoticeAppsPage, new LinearLayout.LayoutParams(-1, -2));
    }

    /** 系统液态玻璃与面板深色染色。 */
    private void buildSysGlass() {
        boolean cp = copyBanner("sysglass");
        boolean glassOn = flag("persist.land.sysglass", "1");
        LinearLayout glassSections = new LinearLayout(this);
        glassSections.setOrientation(LinearLayout.VERTICAL);

        heading(I18n.t("总开关"), cp);
        Card master = card();
        final Card[] exclRef = new Card[1];
        final Card[] bgRef = new Card[1];
        master.toggle(I18n.t("调节系统液态玻璃"), I18n.t("按倍数调节系统玻璃与背景模糊，不含原子岛"), "persist.land.sysglass", "1", enabled -> {
            int vis = enabled ? View.VISIBLE : View.GONE;
            if (exclRef[0] != null) exclRef[0].setVisibility(vis);
            if (bgRef[0] != null) bgRef[0].setVisibility(vis);
            glassSections.setVisibility(vis);
        });
        Card exclGroup = master.group();
        exclRef[0] = exclGroup;
        exclGroup.toggle(I18n.t("排除其他系统弹窗"), I18n.t("指纹弹窗、小窗与分屏菜单等保持原样"),
                "persist.land.sysglass_excl_other", "1");
        exclGroup.setVisibility(glassOn ? View.VISIBLE : View.GONE);

        heading(I18n.t("应用液态玻璃"), true);
        Card appGlass = card();
        appGlass.toggle(I18n.t("负一屏与连接中心"),
                I18n.t("调节这两个应用的原生玻璃材质；负一屏整屏模糊单独设置"),
                "persist.land.sysglass_apps", "0");
        appGlass.slider(I18n.t("负一屏背景模糊"), I18n.t("包括滑动过渡背景与负一屏背景模糊层"),
                HiboardGlass.PROP_BLUR, HiboardGlass.DEFAULT_BLUR,
                0f, 100f, 1f, false, 0, "%");

        heading(I18n.t("深色玻璃"), true);
        Card darkCard = card();
        final Card[] depthRef = new Card[1];
        Runnable syncDark = () -> {
            if (depthRef[0] != null) {
                boolean anyDark = flag(PanelDarkGlass.NOTIFICATION_KEY, "0") || flag(PanelDarkGlass.CONTROL_KEY, "0");
                depthRef[0].setVisibility(anyDark ? View.VISIBLE : View.GONE);
            }
        };
        darkCard.toggle(I18n.t("通知中心深色玻璃"), null, PanelDarkGlass.NOTIFICATION_KEY, "0", v -> syncDark.run());
        darkCard.toggle(I18n.t("控制中心深色玻璃"), null, PanelDarkGlass.CONTROL_KEY, "0", v -> syncDark.run());
        Card depthGroup = darkCard.group();
        depthRef[0] = depthGroup;
        depthGroup.slider(I18n.t("深色深浅（%）"), I18n.t("共用于已开启的面板"), PanelDarkGlass.DEPTH_KEY,
                PanelDarkGlass.DEFAULT_DEPTH, 0f, 100f, 1f, false, 0);
        syncDark.run();

        glassSections.setVisibility(glassOn ? View.VISIBLE : View.GONE);
        root.addView(glassSections, new LinearLayout.LayoutParams(-1, -2));

        heading(glassSections, I18n.t("液态玻璃材质"), true);
        Card c = card(glassSections);
        c.slider(I18n.t("材质强度"), I18n.t("染色浓度，越小越通透"), "persist.land.sysglass_tint", "1", 0f, 3f, 0.05f, false, 2);
        c.slider(I18n.t("模糊半径"), I18n.t("倍数"), "persist.land.sysglass_blur", "1", 0f, 3f, 0.05f, false, 2);
        c.slider(I18n.t("饱和度"), I18n.t("倍数"), "persist.land.sysglass_sat", "1", 0f, 3f, 0.05f, false, 2);
        c.slider(I18n.t("整体不透明度"), I18n.t("倍数，1.00 为原值"), "persist.land.sysglass_alpha", "1", 0f, 1f, 0.05f, false, 2);

        heading(glassSections, I18n.t("样式 0（控制中心等）"), true);
        c = card(glassSections);
        c.slider(I18n.t("材质强度"), I18n.t("染色浓度倍数"), "persist.land.sysglass_zero_tint", "1", 0f, 3f, 0.05f, false, 2);
        c.slider(I18n.t("模糊半径"), I18n.t("倍数"), "persist.land.sysglass_zero_blur", "1", 0f, 3f, 0.05f, false, 2);

        heading(glassSections, I18n.t("高级参数"), true);
        c = card(glassSections);
        c.slider(I18n.t("折射强度"), I18n.t("倍数"), "persist.land.sysglass_refr", "1", 0f, 3f, 0.05f, false, 2);
        c.slider(I18n.t("折射范围"), I18n.t("倍数"), "persist.land.sysglass_refr_r", "1", 0f, 3f, 0.05f, false, 2);
        c.slider(I18n.t("边缘高光强度"), I18n.t("倍数"), "persist.land.sysglass_light", "1", 0f, 3f, 0.05f, false, 2);
        c.slider(I18n.t("边缘高光宽度"), I18n.t("倍数"), "persist.land.sysglass_light_w", "1", 0f, 3f, 0.05f, false, 2);

        heading(I18n.t("下拉背景"), true);
        Card bgCard = card();
        bgCard.choice(I18n.t("背景模糊刷新率"), I18n.t("下次完全展开面板时生效"),
                PanelBlurFps.KEY, PanelBlurFps.SYSTEM,
                new String[]{PanelBlurFps.SYSTEM, PanelBlurFps.BACKGROUND, PanelBlurFps.DISPLAY},
                new String[]{I18n.t("系统默认"), I18n.t("跟随背景"), I18n.t("跟随屏幕")});
        bgCard.toggle(I18n.t("关闭背景缩放"), I18n.t("下拉面板时背景保持 1:1，消除四周镜像收缩"),
                SystemGlass.PROP_BG_NO_SCALE, "1");
        Card bgBlurGroup = bgCard.group();
        bgRef[0] = bgBlurGroup;
        bgBlurGroup.slider(I18n.t("背景模糊"), I18n.t("全屏模糊倍数（最低 0.05，为 0 会导致系统界面崩溃）"),
                "persist.land.sysglass_bg_blur", "1", 0.05f, 5f, 0.05f, false, 2);
        bgBlurGroup.setVisibility(glassOn ? View.VISIBLE : View.GONE);

        heading(I18n.t("桌面"), true);
        Card desktop = card();
        boolean dockOn = flag(LauncherDock.PROP_ON, "0");
        Card[] dockSettingsRef = new Card[1];
        desktop.toggle(I18n.t("Dock 栏"), I18n.t("调节 Dock 栏的浓度、不透明度与模糊强度，仍由系统绘制"),
                LauncherDock.PROP_ON, "0", enabled -> {
                    if (dockSettingsRef[0] != null) {
                        dockSettingsRef[0].setVisibility(enabled ? View.VISIBLE : View.GONE);
                    }
                });
        Card dockSettings = desktop.group();
        dockSettingsRef[0] = dockSettings;
        dockSettings.slider(I18n.t("浓度"), I18n.t("遮罩与底色的透明度倍数"), "persist.land.dock_tint", "1", 0f, 3f, 0.05f, false, 2);
        dockSettings.slider(I18n.t("整体不透明度"), I18n.t("材质 alpha 倍数"), "persist.land.dock_alpha", "1", 0f, 1f, 0.05f, false, 2);
        dockSettings.slider(I18n.t("模糊强度"), I18n.t("1.00 为系统原值，只往下降"), "persist.land.dock_blur", "1", 0f, 1f, 0.05f, false, 2);
        dockSettings.setVisibility(dockOn ? View.VISIBLE : View.GONE);

        boolean widgetOn = flag(LauncherWidget.PROP_ON, "0");
        Card[] widgetSettingsRef = new Card[1];
        desktop.toggle(I18n.t("桌面小组件"), I18n.t("调节小组件背景板的不透明度，仍由系统绘制"),
                LauncherWidget.PROP_ON, "0", enabled -> {
                    if (widgetSettingsRef[0] != null) {
                        widgetSettingsRef[0].setVisibility(enabled ? View.VISIBLE : View.GONE);
                    }
                });
        Card widgetSettings = desktop.group();
        widgetSettingsRef[0] = widgetSettings;
        widgetSettings.slider(I18n.t("背景不透明度"), I18n.t("0.00 完全隐藏背景板，1.00 为原值"),
                "persist.land.widget_alpha", "1", 0f, 1f, 0.05f, false, 2);
        widgetTextColorRow(widgetSettings, "深色背景文字（原白字）", WidgetTextColor.WHITE);
        widgetTextColorRow(widgetSettings, "浅色背景文字（原黑字）", WidgetTextColor.BLACK);
        widgetSettings.setVisibility(widgetOn ? View.VISIBLE : View.GONE);

        footer(I18n.t("倍数 1.00 为系统原值；点按滑块右侧数值可恢复默认。原子岛不受本页影响。"));
    }

    private void widgetTextColorRow(Card card, String label, String key) {
        TextView value = valueText();
        Runnable refresh = () -> {
            int color = WidgetTextColor.parse(Prop.get(key, WidgetTextColor.AUTO));
            value.setText(color == 0 ? I18n.t("跟随系统") : WidgetTextColor.format(color));
        };
        refresh.run();
        card.row(I18n.t(label), null, withChevron(value), v -> {
            android.widget.EditText input = new android.widget.EditText(this);
            input.setSingleLine(true);
            input.setHint("#FFFFFF");
            input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            int previous = WidgetTextColor.parse(Prop.get(key, WidgetTextColor.AUTO));
            if (previous != 0) input.setText(WidgetTextColor.format(previous));
            FrameLayout box = new FrameLayout(this);
            styleInput(input);
            box.addView(input);
            new DialogBuilder().setTitle(I18n.t(label)).setView(box)
                    .setMessage(I18n.t("输入六位 HEX 色值，例如 #FFAA00；留空则跟随系统。"))
                    .setNegativeButton(I18n.t("取消"), null)
                    .setPositiveButton(I18n.t("保存"), (d, w) -> {
                        String text = input.getText().toString().trim();
                        int color = WidgetTextColor.parse(text);
                        if (!text.isEmpty() && color == 0) {
                            toast(I18n.t("请输入有效的六位 HEX 色值"));
                            return;
                        }
                        if (setSetting(key, color == 0 ? WidgetTextColor.AUTO : WidgetTextColor.format(color))) refresh.run();
                        else toast(I18n.t(WRITE_FAIL));
                    }).show();
        });
    }

    /** 通知中心背景、顶部时间与日期。 */
    private void buildNc() {
        boolean cp = copyBanner("nc");
        buildNcBackground(cp);

        heading(I18n.t("时间与日期"), true);
        Card c = card();
        c.toggle(I18n.t("大号居中"), I18n.t("日期在上、大号时间在下居中显示"), "persist.land.nc_bigclock", "1");
        c.toggle(I18n.t("日期单行"), I18n.t("日期与星期合并为一行"), "persist.land.nc_date_oneline", "1");
        c.toggle(I18n.t("显示农历"), I18n.t("在公历日期后附加农历"), "persist.land.nc_date_lunar", "0");
        c.slider(I18n.t("时间字号"), I18n.t("倍数，超宽时自动缩小"), "persist.land.nc_clock_scale", "2", 1f, 3f, 0.05f, false, 2);
        c.slider(I18n.t("下移距离"), I18n.t("竖屏整体下移，单位 dp"), "persist.land.nc_clock_offset", "42", 0f, 200f, 1f, false, 0);
        c.slider(I18n.t("时钟与通知间距"), I18n.t("竖屏大号居中生效，单位 dp，0 为默认"), "persist.land.nc_notify_gap", "0", -24f, 120f, 1f, false, 0);

        heading(I18n.t("上滑顶部模糊"), true);
        c = card();
        final Card[] blurExtRef = new Card[1];
        c.toggle(I18n.t("延长顶部模糊"), I18n.t("上滑通知时模糊延伸至时间下方，避免重叠"), "persist.land.nc_top_blur", "1",
                enabled -> { if (blurExtRef[0] != null) blurExtRef[0].setVisibility(enabled ? View.VISIBLE : View.GONE); });
        Card blurExtGroup = c.group();
        blurExtRef[0] = blurExtGroup;
        blurExtGroup.slider(I18n.t("模糊延伸"), I18n.t("时间下方额外延伸距离，单位 dp"), "persist.land.nc_top_blur_ext", "40", 0f, 200f, 1f, false, 0);
        blurExtGroup.setVisibility(flag("persist.land.nc_top_blur", "1") ? View.VISIBLE : View.GONE);
        c.slider(I18n.t("模糊渐入"), I18n.t("上滑渐现距离，单位 dp，0 为立即显示"), "persist.land.nc_top_blur_fade", "60", 0f, 200f, 1f, false, 0);

        heading(I18n.t("字体"), true);
        c = card();
        c.fontCards(I18n.t("时间字体"), I18n.t("跟随锁屏时同步锁屏字体"), "persist.land.nc_clock_font", "sys",
                CLOCK_FONT_VALUES, clockFontLabels());
        c.slider(I18n.t("字重"), I18n.t("仅自选字体生效"), "persist.land.nc_clock_wght", "-1", 100f, 900f, 50f, true, 0);
        buildNcTextGlass();

        heading(I18n.t("横屏"), true);
        c = card();
        final Card[] landSideRef = new Card[1];
        c.toggle(I18n.t("横屏分栏"), I18n.t("时间日期与通知左右分栏"), "persist.land.nc_land_split", "1",
                enabled -> { if (landSideRef[0] != null) landSideRef[0].setVisibility(enabled ? View.VISIBLE : View.GONE); });
        Card landSideGroup = c.group();
        landSideRef[0] = landSideGroup;
        landSideGroup.segmented(I18n.t("时间日期位置"), I18n.t("通知显示在另一侧"), "persist.land.nc_land_side", "left",
                new String[]{"left", "right"}, new String[]{I18n.t("左半屏"), I18n.t("右半屏")});
        landSideGroup.setVisibility(flag("persist.land.nc_land_split", "1") ? View.VISIBLE : View.GONE);

        footer(I18n.t("点按滑块右侧数值可恢复默认。"));
    }

    private void buildNcBackground(boolean gapAbove) {
        heading(I18n.t("背景"), gapAbove);
        Card card = card();
        String[] modes = {NcBackgroundImage.SYSTEM, NcBackgroundImage.WALLPAPER, NcBackgroundImage.CUSTOM};
        String[] labels = {I18n.t("系统默认"), I18n.t("桌面壁纸"), I18n.t("自选图片")};
        int selected = Math.max(0, indexOf(modes, Prop.get(NcBackgroundImage.MODE, NcBackgroundImage.SYSTEM)));
        boolean hasImage = NcBackgroundImage.file(Prop.get(NcBackgroundImage.IMAGE, "")) != null;
        TextView value = valueText();
        value.setText(labels[selected]);
        card.row(I18n.t("背景来源"), I18n.t("横屏仍使用系统默认"), withChevron(value), v -> {
            if (importingBackground) return;
            new DialogBuilder().setTitle(I18n.t("背景来源"))
                    .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                        dialog.dismiss();
                        if (which == 2 && !hasImage) {
                            pickNcBackground();
                        } else if (setSetting(NcBackgroundImage.MODE, modes[which])) {
                            rebuild();
                        } else {
                            toast(I18n.t(WRITE_FAIL));
                        }
                    }).setNegativeButton(I18n.t("取消"), null).show();
        });
        card.toggle(I18n.t("同步到控制中心"), I18n.t("竖屏沿用相同背景"),
                NcBackgroundImage.SYNC_CONTROL_CENTER, "0");
        if (selected == 1) footer(I18n.t("动态壁纸取最近一次桌面画面，返回桌面后自动刷新。"));
        if (selected == 2) {
            card.link(I18n.t("更换图片"), I18n.t("居中裁切铺满"), this::pickNcBackground);
            card.dangerLink(I18n.t("清除自选图片"), I18n.t("恢复系统默认"), this::clearNcBackground);
        }
    }

    private void pickNcBackground() {
        if (importingBackground) return;
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), PICK_NC_BACKGROUND);
        } catch (android.content.ActivityNotFoundException e) {
            toast(I18n.t("找不到系统图片选择器"));
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_NC_BACKGROUND || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        importingBackground = true;
        NcBackgroundImage.IO.execute(() -> {
            boolean saved = saveNcBackground(uri);
            runOnUiThread(() -> {
                importingBackground = false;
                if (isFinishing() || isDestroyed()) return;
                if (saved) rebuild();
                else toast(I18n.t("无法保存图片，请重试"));
            });
        });
    }

    private boolean saveNcBackground(Uri uri) {
        io.github.libxposed.service.XposedService service = Prop.service();
        if (service == null) return false;
        String id = java.util.UUID.randomUUID().toString().replace("-", "");
        String file = NcBackgroundImage.file(id);
        String previous = NcBackgroundImage.file(Prop.get(NcBackgroundImage.IMAGE, ""));
        boolean saved = false;
        try {
            Bitmap bitmap = NcBackgroundImage.decode(ImageDecoder.createSource(getContentResolver(), uri));
            try (ParcelFileDescriptor.AutoCloseOutputStream out =
                         new ParcelFileDescriptor.AutoCloseOutputStream(service.openRemoteFile(file))) {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) throw new IOException("JPEG encode failed");
            } finally {
                bitmap.recycle();
            }
            saved = Prop.edit(e -> e.putString("nc_background_image", id)
                    .putString(Prop.target(NcBackgroundImage.MODE), NcBackgroundImage.CUSTOM));
            return saved;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "nc background import failed", e);
            return false;
        } finally {
            String unused = saved ? previous : file;
            if (unused != null) deleteNcBackground(service, unused);
        }
    }

    private void clearNcBackground() {
        if (importingBackground) return;
        String file = NcBackgroundImage.file(Prop.get(NcBackgroundImage.IMAGE, ""));
        io.github.libxposed.service.XposedService service = Prop.service();
        if (service == null || !Prop.edit(e -> e.remove("nc_background_image")
                .putString(Prop.target(NcBackgroundImage.MODE), NcBackgroundImage.SYSTEM))) {
            toast(I18n.t(WRITE_FAIL));
            return;
        }
        if (file != null) NcBackgroundImage.IO.execute(() -> deleteNcBackground(service, file));
        rebuild();
    }

    private static void deleteNcBackground(io.github.libxposed.service.XposedService service, String file) {
        try {
            service.deleteRemoteFile(file);
        } catch (RuntimeException e) {
            Log.w(TAG, "nc background cleanup failed", e);
        }
    }

    private void buildNcTextGlass() {
        heading(I18n.t("文字玻璃材质"), true);
        Card c = card();
        final Card[] glassRef = new Card[1];
        c.toggle(I18n.t("启用文字玻璃"), I18n.t("在时间与日期笔画内渲染玻璃，时钟改为原位淡入淡出"),
                "persist.land.nc_text_glass", "0",
                enabled -> { if (glassRef[0] != null) glassRef[0].setVisibility(enabled ? View.VISIBLE : View.GONE); });
        Card g = c.group();
        glassRef[0] = g;
        g.subhead(I18n.t("基础"));
        g.slider(I18n.t("染色强度"), I18n.t("倍数"), "persist.land.nc_text_glass_tint", "1", 0f, 3f, 0.05f, false, 2);
        g.slider(I18n.t("模糊半径"), I18n.t("倍数"), "persist.land.nc_text_glass_blur", "1", 0f, 3f, 0.05f, false, 2);
        g.slider(I18n.t("饱和度"), I18n.t("倍数"), "persist.land.nc_text_glass_sat", "1", 0f, 3f, 0.05f, false, 2);
        g.slider(I18n.t("整体不透明度"), I18n.t("倍数"), "persist.land.nc_text_glass_alpha", "1", 0f, 1f, 0.05f, false, 2);

        g.subhead(I18n.t("折射"));
        g.slider(I18n.t("折射强度"), I18n.t("倍数"), "persist.land.nc_text_glass_refr", "1", 0f, 3f, 0.05f, false, 2);
        g.slider(I18n.t("折射范围"), I18n.t("倍数"), "persist.land.nc_text_glass_refr_r", "1", 0f, 3f, 0.05f, false, 2);

        g.subhead(I18n.t("边缘高光"));
        g.slider(I18n.t("边缘高光强度"), I18n.t("倍数"), "persist.land.nc_text_glass_light", "1", 0f, 3f, 0.05f, false, 2);
        g.slider(I18n.t("边缘高光宽度"), I18n.t("倍数"), "persist.land.nc_text_glass_light_w", "1", 0f, 3f, 0.05f, false, 2);
        g.setVisibility(flag("persist.land.nc_text_glass", "0") ? View.VISIBLE : View.GONE);
    }

    private void buildSb() {
        boolean hasPack = copyBanner("sb");
        statusBarPage = new StatusBarPage(this, cTitle, cSummary, cAccent, cTrackOff, hasPack);
        root.addView(statusBarPage);
    }

    static final String WRITE_FAIL = "保存失败：未连接 LSPosed 服务";
    private static final String K_NO_AUTOCHECK = "persist.land.updater_no_autocheck", UPDATER = "com.bbk.updater";
    private static final String SYSTEM_FRAMEWORK = "system";

    /** 「开放实况通知白名单」需要系统框架（system）在作用域里：未勾选时向 LSPosed 申请并提示重启生效。 */
    void ensureSystemFrameworkScope() {
        io.github.libxposed.service.XposedService s = Prop.service();
        if (s == null) return;
        try {
            if (s.getScope().contains(SYSTEM_FRAMEWORK)) return;
            s.requestScope(java.util.Collections.singletonList(SYSTEM_FRAMEWORK),
                    new io.github.libxposed.service.XposedService.OnScopeEventListener() {
                        @Override
                        public void onScopeRequestApproved(java.util.List<String> approved) {
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed()) {
                                    toast(I18n.t("已添加系统框架作用域，重启手机后生效"));
                                }
                            });
                        }

                        @Override
                        public void onScopeRequestFailed(String message) {
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed()) {
                                    toast(I18n.f("请在 LSPosed 中勾选系统框架（%s）后重启手机", SYSTEM_FRAMEWORK));
                                }
                            });
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "request system framework scope: " + t);
            toast(I18n.f("请在 LSPosed 中勾选系统框架（%s）后重启手机", SYSTEM_FRAMEWORK));
        }
    }

    /** 「禁止检查更新」需要系统升级在作用域里：旧版本升级上来的用户没有勾选时向 LSPosed 申请。 */
    private void ensureUpdaterScope() {
        io.github.libxposed.service.XposedService s = Prop.service();
        if (s == null) return;
        try {
            if (s.getScope().contains(UPDATER)) return;
            s.requestScope(java.util.Collections.singletonList(UPDATER),
                    new io.github.libxposed.service.XposedService.OnScopeEventListener() {
                        @Override
                        public void onScopeRequestApproved(java.util.List<String> approved) {
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed()) toast(I18n.t("已添加系统升级作用域，重启手机后生效"));
                            });
                        }

                        @Override
                        public void onScopeRequestFailed(String message) {
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed()) {
                                    toast(I18n.f("请在 LSPosed 中勾选系统升级（%s）后重启手机", UPDATER));
                                }
                            });
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "request scope: " + t);
            toast(I18n.f("请在 LSPosed 中勾选系统升级（%s）后重启手机", UPDATER));
        }
    }

    /** 未连接 LSPosed 服务：配置只走 LSPosed 远程偏好，提示用户去框架里激活模块。 */
    private void buildInactive() {
        heading(I18n.t("模块未激活"), false);
        Card c = card();
        c.row(I18n.t("未连接 LSPosed 服务"), I18n.t("配置通过 LSPosed 模块通道同步，请按以下步骤激活"), null, null);
        c.row(I18n.t("1. 启用模块"), I18n.t("在 LSPosed 管理器中启用 FucSuperX"), null, null);
        c.row(I18n.t("2. 勾选作用域"),
                I18n.t("系统界面 com.android.systemui、com.vivo.systemuiplugin、设置 com.android.settings；使用「禁止检查更新」时再勾选系统升级 com.bbk.updater"),
                null, null);
        c.row(I18n.t("3. 软重启生效"), I18n.t("在 LSPosed 右上角执行软重启（或重启手机）后重新打开本页"), null, null);
        heading(I18n.t("系统"), true);
        addLanguageRow(card());
        if (isMainPage()) buildAbout();
        footer(I18n.t("已激活仍提示未连接：请确认 LSPosed 支持 libxposed API 101+ 且已重启生效。"));
    }

    // ---------------- 抄作业：参数包导出 / 导入 / 备份 ----------------
    private static final String K_PACK_NAME = "pack_name"; // 当前参数包名称（模块界面本地）

    /** 该功能正在使用参数包时在页首提示；返回是否显示了提示（决定下一个分组标题的上边距）。 */
    private boolean copyBanner(String sec) {
        if (!Prop.using(sec)) return false;
        heading(I18n.t("抄作业"), false);
        Card c = card();
        c.link(I18n.t("正在使用参数包"), I18n.t("本页可分享的功能开关与参数将存入参数包，点击管理"), () ->
                startActivity(new Intent(this, SettingsActivity.class).putExtra(EXTRA_PAGE, PAGE_COPY)));
        return true;
    }

    private static String packSummary(int[] counts) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Pack.SECTIONS.length; i++) {
            if (counts[i] <= 0) continue;
            if (b.length() > 0) b.append(" · ");
            b.append(I18n.t(Pack.NAMES[i])).append(' ').append(counts[i]);
        }
        return b.length() == 0 ? I18n.t("空") : b.toString();
    }

    private void buildCopy() {
        heading(I18n.t("分享"), false);
        Card c = card();
        c.link(I18n.t("导出参数包"), I18n.t("复制当前全部可分享功能参数的分享码"), this::exportPack);
        c.link(I18n.t("导入参数包"), I18n.t("自动读取剪贴板，也可手动粘贴"), this::importPack);

        heading(I18n.t("当前参数包"), true);
        c = card();
        int[] cnt = packCounts();
        boolean loaded = java.util.Arrays.stream(cnt).sum() > 0;
        String name = ui().getString(K_PACK_NAME, "");
        TextView st = valueText();
        st.setText(!loaded ? I18n.t("未导入") : name.isEmpty() ? I18n.t("已导入") : name);
        c.row(I18n.t("参数包状态"), loaded ? packSummary(cnt) : I18n.t("尚未导入，可导入分享码或加载备份"), st, null);
        for (int i = 0; i < Pack.SECTIONS.length; i++) {
            final String sec = Pack.SECTIONS[i];
            if (cnt[i] == 0 && !Prop.using(sec)) continue;
            c.toggle(I18n.t(Pack.NAMES[i]), cnt[i] > 0 ? I18n.f("%d 项参数", cnt[i]) : I18n.t("当前包不含此分组"),
                    () -> Prop.using(sec), on -> on ? startUsing(sec) : stopUsing(sec));
        }
        if (loaded) c.dangerLink(I18n.t("清除参数包"), I18n.t("移除参数包并关闭以上开关"), this::clearPack);

        heading(I18n.t("本地备份"), true);
        c = card();
        c.link(I18n.t("备份当前参数"), I18n.t("保存当前生效参数到本地"), () ->
                askName(I18n.t("备份当前参数"), "", n -> saveBackup(n, currentValues())));
        Backup def = defaultBackup();
        TextView dv = valueText();
        dv.setText(def == null ? I18n.t("未设置") : def.name);
        c.row(I18n.t("默认参数包"), I18n.t("关闭参数包时自动恢复为该备份"), withChevron(dv), v -> chooseDefault());
        for (Backup b : backups()) {
            Pack.Parsed p = parsedOf(b);
            TextView tag = null;
            if (def != null && def.id.equals(b.id)) {
                tag = valueText();
                tag.setText(I18n.t("默认"));
                tag.setTextColor(cAccent);
            }
            c.row(b.name, fmtTime(b.time, "MM-dd HH:mm") + " · " + (p == null ? I18n.t("已损坏") : packSummary(p.counts)),
                    withChevron(tag), v -> backupMenu(b));
        }
        footer(I18n.t("开启参数包时，功能页修改仅存入参数包，不影响个人设置。关闭或清除后恢复为默认参数包（若已设置）或个人设置。备份仅存本机。"));
        footer(I18n.t("包含各功能开关、Dock、小组件颜色与应用列表。多任务、中轴微调、语言、诊断、系统更新策略和设置入口保留本机设置；图片文件不会写入分享码或本地参数备份，自选背景使用本机已选图片。"));
    }

    private int[] packCounts() {
        int[] n = new int[Pack.SECTIONS.length];
        for (int i = 0; i < Pack.SECTIONS.length; i++)
            for (String[] kd : Pack.KEYS[i])
                if (!kd[0].isEmpty() && Prop.has("persist.land." + Pack.PK + kd[0])) n[i]++;
        return n;
    }

    /** 当前实际生效的全部可分享参数。 */
    private java.util.Map<String, String> currentValues() {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        for (String[][] sec : Pack.KEYS)
            for (String[] kd : sec)
                if (!kd[0].isEmpty()) m.put(kd[0], Prop.get("persist.land." + kd[0], kd[1]).trim());
        return m;
    }

    private boolean copyText(String s) {
        android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
        if (cm == null) {
            toast(I18n.t("剪贴板不可用"));
            return false;
        }
        cm.setPrimaryClip(android.content.ClipData.newPlainText(I18n.t("FucSuperX 参数包"), s));
        return true;
    }

    private void exportPack() {
        try {
            String code = Pack.encode(currentValues());
            if (copyText(code)) toast(code.equals(Pack.MAGIC) ? I18n.t("已复制分享码（全为默认参数）") : I18n.t("已复制分享码"));
        } catch (Throwable t) {
            Log.w(TAG, "export pack: " + t);
            toast(I18n.f("导出失败：%s", t.getMessage()));
        }
    }

    private String clipText() {
        try {
            android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
            android.content.ClipData d = cm == null ? null : cm.getPrimaryClip();
            if (d == null || d.getItemCount() == 0) return null;
            CharSequence t = d.getItemAt(0).coerceToText(this);
            return t == null ? null : t.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    void importIosPreset() {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setHint(I18n.t("粘贴 iOS-Signal 预设 JSON"));
        input.setTextSize(13);
        input.setMinLines(3);
        input.setMaxLines(6);
        styleInput(input);
        new DialogBuilder().setTitle(I18n.t("导入 iOS-Signal 预设"))
                .setView(input)
                .setNegativeButton(I18n.t("取消"), null)
                .setPositiveButton(I18n.t("下一步"), (d, w) -> {
                    IosPreset preset;
                    try {
                        preset = IosPreset.parse(input.getText().toString());
                    } catch (org.json.JSONException invalid) {
                        toast(I18n.t("预设无效、无兼容项或超过 16 KiB"));
                        return;
                    }
                    new DialogBuilder().setTitle(I18n.t("导入 iOS-Signal 预设"))
                            .setMessage(I18n.f("写入 %d 项，跳过 %d 项。仅转换缩放、间距、时钟字号与字重、制式和闪电开关。应用前自动备份当前参数。",
                                    preset.changes.size(), preset.skipped))
                            .setNegativeButton(I18n.t("取消"), null)
                            .setPositiveButton(I18n.t("导入并使用"), (dialog, which) -> {
                                if (!Prop.remote()) {
                                    toast(I18n.t(WRITE_FAIL));
                                    return;
                                }
                                if (!storeBackup(I18n.t("导入 iOS 预设前"), currentValues())) {
                                    toast(I18n.t("备份失败"));
                                    return;
                                }
                                if (!Prop.edit(e -> preset.changes.forEach((k, v) -> e.putString(Prop.target(k), v)))) {
                                    toast(I18n.t(WRITE_FAIL));
                                    return;
                                }
                                toast(I18n.t("已应用兼容参数"));
                                rebuild();
                            }).show();
                }).show();
    }

    private void importPack() {
        String clip = clipText();
        if (Pack.looksLike(clip)) {
            tryImport(clip);
            return;
        }
        android.widget.EditText et = new android.widget.EditText(this);
        et.setHint(I18n.f("粘贴「%s」开头的分享码", Pack.MAGIC));
        et.setTextSize(13);
        et.setMinLines(2);
        et.setMaxLines(6);
        FrameLayout box = new FrameLayout(this);
        styleInput(et);
        box.addView(et);
        new DialogBuilder()
                .setTitle(I18n.t("导入参数包"))
                .setMessage(I18n.t("未在剪贴板检测到分享码，请手动粘贴"))
                .setView(box)
                .setNegativeButton(I18n.t("取消"), null)
                .setPositiveButton(I18n.t("下一步"), (d, w) -> tryImport(et.getText().toString()))
                .show();
    }

    private void tryImport(String text) {
        Pack.Parsed p;
        try {
            p = Pack.parse(text);
        } catch (IllegalArgumentException e) {
            toast(I18n.f("未找到以「%s」开头的分享码", Pack.MAGIC));
            return;
        } catch (Throwable t) {
            toast(I18n.f("无效的分享码：%s", t.getMessage()));
            return;
        }
        StringBuilder msg = new StringBuilder();
        msg.append(p.changed == 0 ? I18n.t("全部为默认参数") : I18n.f("含 %d 项自定义改动，其余为默认", p.changed));
        if (p.skipped > 0) msg.append('\n').append(I18n.f("已忽略 %d 项不兼容参数", p.skipped));
        if (NcBackgroundImage.CUSTOM.equals(p.values.get("nc_background_mode"))) {
            msg.append('\n').append(I18n.t("自选背景使用本机已选图片；此参数包不含图片，未选图片时使用系统默认。"));
        }
        msg.append("\n\n").append(I18n.t("「导入并使用」会替换当前参数包，「存为备份」仅保存不生效。"));
        new DialogBuilder()
                .setTitle(I18n.t("导入参数包"))
                .setMessage(msg)
                .setNegativeButton(I18n.t("取消"), null)
                .setNeutralButton(I18n.t("存为备份"), (d, w) -> askName(I18n.t("存为备份"), "", n -> saveBackup(n, p.values)))
                .setPositiveButton(I18n.t("导入并使用"), (d, w) -> usePack(p, I18n.t("导入的参数包")))
                .show();
    }

    /** 把参数包载入为当前参数包，并打开包里含有的各分组的使用开关。 */
    private void usePack(Pack.Parsed p, String name) {
        if (!Prop.writePack(p.values, p.sections())) {
            toast(I18n.t(WRITE_FAIL));
            return;
        }
        ensurePackScope("island");
        ui().edit().putString(K_PACK_NAME, name).apply();
        toast(I18n.f("已启用「%s」", name));
        rebuild();
    }

    private void ensurePackScope(String sec) {
        if ("island".equals(sec) && flag(IslandWhitelist.PROP_ON, "0")) ensureSystemFrameworkScope();
    }

    private boolean startUsing(String sec) {
        if (!Prop.setUsing(sec)) return false;
        ensurePackScope(sec);
        return true;
    }

    /** 关闭某分组的参数包：设置了默认参数包（且包含这部分）时用它的参数覆盖自己的设置。 */
    private boolean stopUsing(String sec) {
        Backup def = defaultBackup();
        Pack.Parsed p = parsedOf(def);
        int i = java.util.Arrays.asList(Pack.SECTIONS).indexOf(sec);
        boolean apply = p != null && i >= 0 && p.counts[i] > 0;
        if (!Prop.stopUsing(sec, apply ? p.values : null)) return false;
        ensurePackScope(sec);
        if (apply) toast(I18n.f("已恢复默认参数包「%s」", def.name));
        return true;
    }

    private void clearPack() {
        Backup def = defaultBackup();
        Pack.Parsed p = parsedOf(def);
        String msg = p != null
                ? I18n.f("清除后将恢复为默认参数包「%s」（会覆盖个人设置），本地备份不受影响。", def.name)
                : I18n.t("清除后将恢复为个人设置，本地备份不受影响。");
        new DialogBuilder()
                .setTitle(I18n.t("清除参数包"))
                .setMessage(msg)
                .setNegativeButton(I18n.t("取消"), null)
                .setPositiveButton(I18n.t("清除"), (d, w) -> {
                    if (!Prop.clearPack(p == null ? null : p.values)) {
                        toast(I18n.t(WRITE_FAIL));
                    } else {
                        ensurePackScope("island");
                        ui().edit().remove(K_PACK_NAME).apply();
                        toast(I18n.t("已清除参数包"));
                    }
                    rebuild();
                })
                .show();
    }

    // ----- 备份（只存在模块界面本地，不需要 LSPosed 服务） -----

    private static final class Backup {
        String id, name, code;
        long time;
    }

    /** 备份列表的存储键（分享码格式变过，旧开发版备份不再读取）。 */
    private static final String BACKUPS = "list_v2";

    private android.content.SharedPreferences packs() {
        return getSharedPreferences("packs", MODE_PRIVATE);
    }

    /** 全部备份，最新的在前。 */
    private java.util.List<Backup> backups() {
        java.util.List<Backup> r = new java.util.ArrayList<>();
        try {
            org.json.JSONArray a = new org.json.JSONArray(packs().getString(BACKUPS, "[]"));
            for (int i = 0; i < a.length(); i++) {
                org.json.JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                Backup b = new Backup();
                b.id = o.optString("id");
                b.name = o.optString("name");
                b.code = o.optString("code");
                b.time = o.optLong("time");
                if (!b.id.isEmpty() && !b.code.isEmpty()) r.add(b);
            }
        } catch (Throwable t) {
            Log.w(TAG, "backups: " + t);
        }
        return r;
    }

    private boolean saveBackups(java.util.List<Backup> list) {
        try {
            org.json.JSONArray a = new org.json.JSONArray();
            for (Backup b : list) {
                a.put(new org.json.JSONObject().put("id", b.id).put("name", b.name).put("code", b.code).put("time", b.time));
            }
            return packs().edit().putString(BACKUPS, a.toString()).commit();
        } catch (Throwable t) {
            Log.w(TAG, "save backups: " + t);
            return false;
        }
    }

    private Backup defaultBackup() {
        String id = packs().getString("default", "");
        if (id.isEmpty()) return null;
        for (Backup b : backups()) if (b.id.equals(id)) return b;
        return null;
    }

    private static Pack.Parsed parsedOf(Backup b) {
        if (b == null) return null;
        try {
            return Pack.parse(b.code);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean hasBackupId(java.util.List<Backup> list, String id) {
        for (Backup x : list) if (x.id.equals(id)) return true;
        return false;
    }

    private void saveBackup(String name, java.util.Map<String, String> values) {
        if (!storeBackup(name, values)) {
            toast(I18n.t("备份失败"));
            return;
        }
        toast(I18n.f("已备份「%s」", name));
        rebuild();
    }

    private boolean storeBackup(String name, java.util.Map<String, String> values) {
        java.util.List<Backup> list = backups();
        Backup b = new Backup();
        b.time = System.currentTimeMillis();
        b.id = Long.toString(b.time, 36);
        while (hasBackupId(list, b.id)) b.id += "x"; // 同一毫秒内连续备份
        b.name = name;
        b.code = Pack.encode(values);
        list.add(0, b);
        return saveBackups(list);
    }

    /** 输入名称；留空时用当前时间命名。 */
    private void askName(String title, String preset, java.util.function.Consumer<String> done) {
        android.widget.EditText et = new android.widget.EditText(this);
        et.setSingleLine(true);
        et.setHint(I18n.t("留空则用当前时间命名"));
        et.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});
        et.setText(preset);
        et.setSelection(et.getText().length());
        FrameLayout box = new FrameLayout(this);
        styleInput(et);
        box.addView(et);
        new DialogBuilder()
                .setTitle(title)
                .setView(box)
                .setNegativeButton(I18n.t("取消"), null)
                .setPositiveButton(I18n.t("保存"), (d, w) -> {
                    String n = et.getText().toString().trim().replaceAll("\\s+", " ");
                    done.accept(n.isEmpty() ? fmtTime(System.currentTimeMillis(), "yyyy-MM-dd HH:mm:ss") : n);
                })
                .show();
    }

    private static String fmtTime(long t, String pattern) {
        return new java.text.SimpleDateFormat(pattern, I18n.locale()).format(new java.util.Date(t));
    }

    private void backupMenu(Backup b) {
        Backup def = defaultBackup();
        boolean isDef = def != null && def.id.equals(b.id);
        String[] items = {
                I18n.t("加载并使用"), I18n.t("复制分享码"),
                isDef ? I18n.t("取消默认参数包") : I18n.t("设为默认参数包"),
                I18n.t("重命名"), I18n.t("删除")
        };
        new DialogBuilder()
                .setTitle(b.name)
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0: {
                            Pack.Parsed p = parsedOf(b);
                            if (p == null) toast(I18n.t("备份已损坏"));
                            else usePack(p, b.name);
                            break;
                        }
                        case 1:
                            if (copyText(b.code)) toast(I18n.f("已复制「%s」的分享码", b.name));
                            break;
                        case 2:
                            packs().edit().putString("default", isDef ? "" : b.id).commit();
                            toast(isDef ? I18n.t("已取消默认参数包") : I18n.t("已设为默认参数包"));
                            rebuild();
                            break;
                        case 3:
                            askName(I18n.t("重命名"), b.name, n -> renameBackup(b.id, n));
                            break;
                        default:
                            deleteBackup(b, isDef);
                    }
                })
                .show();
    }

    private void renameBackup(String id, String name) {
        java.util.List<Backup> list = backups();
        for (Backup x : list) if (x.id.equals(id)) x.name = name;
        if (!saveBackups(list)) toast(I18n.t("重命名失败"));
        rebuild();
    }

    private void deleteBackup(Backup b, boolean isDef) {
        String msg = isDef
                ? I18n.f("删除「%s」？删除后将不再有默认参数包。", b.name)
                : I18n.f("删除「%s」？", b.name);
        new DialogBuilder()
                .setTitle(I18n.t("删除备份"))
                .setMessage(msg)
                .setNegativeButton(I18n.t("取消"), null)
                .setPositiveButton(I18n.t("删除"), (d, w) -> {
                    java.util.List<Backup> list = backups();
                    list.removeIf(x -> x.id.equals(b.id));
                    saveBackups(list);
                    if (isDef) packs().edit().remove("default").commit();
                    toast(I18n.t("已删除"));
                    rebuild();
                })
                .show();
    }

    private void chooseDefault() {
        java.util.List<Backup> list = backups();
        if (list.isEmpty()) {
            toast(I18n.t("还没有备份"));
            return;
        }
        Backup def = defaultBackup();
        String[] items = new String[list.size() + 1];
        items[0] = I18n.t("不设置");
        int sel = 0;
        for (int i = 0; i < list.size(); i++) {
            items[i + 1] = list.get(i).name;
            if (def != null && def.id.equals(list.get(i).id)) sel = i + 1;
        }
        new DialogBuilder()
                .setTitle(I18n.t("默认参数包"))
                .setSingleChoiceItems(items, sel, (d, w) -> {
                    packs().edit().putString("default", w == 0 ? "" : list.get(w - 1).id).commit();
                    d.dismiss();
                    rebuild();
                })
                .setNegativeButton(I18n.t("取消"), null)
                .show();
    }

    private void footer(String s) {
        footer(root, s);
    }

    void footer(LinearLayout parent, String s) {
        TextView foot = text(s, 12.5f, cHeading, false);
        foot.setLineSpacing(dp(2), 1f);
        foot.setPadding(dp(24), dp(10), dp(24), 0);
        parent.addView(foot);
    }

    // ---------------- 顶栏 ----------------

    private void buildBar() {
        bar = new SettingsStatusBarController.HeaderLayout(this);
        frame.addView(bar, new FrameLayout.LayoutParams(-1, dp(88), Gravity.TOP));

        // 返回键：38dp 圆形，左 20dp，垂直居中
        backBtn = new View(this) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override
            protected void onDraw(Canvas c) {
                p.setColor(cIcon);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(2f));
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
                float cx = getWidth() / 2f - dp(1.5f), cy = getHeight() / 2f, s = dp(5.5f);
                c.drawLine(cx + s * 0.55f, cy - s, cx - s * 0.45f, cy, p);
                c.drawLine(cx - s * 0.45f, cy, cx + s * 0.55f, cy + s, p);
            }
        };
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(cCircle);
        backBtn.setBackground(circle);
        backBtn.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        backBtn.setElevation(dp(dark ? 0 : 3));
        backBtn.setOutlineAmbientShadowColor(0x40000000);
        backBtn.setOutlineSpotShadowColor(0x33000000);
        backBtn.setContentDescription(I18n.t("返回"));
        pressScale(backBtn);
        backBtn.setOnClickListener(v -> finish());
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(dp(38), dp(38), Gravity.START | Gravity.CENTER_VERTICAL);
        bl.leftMargin = dp(20);
        bar.addView(backBtn, bl);

        String barTitle = island ? I18n.t("原子岛")
                : islandWl ? I18n.t("实况通知白名单")
                : islandNoti ? I18n.t("选择应用")
                : sysglass ? I18n.t("系统液态玻璃")
                : nc ? I18n.t("通知中心")
                : sb ? I18n.t("状态栏")
                : recents ? I18n.t("多任务")
                : copy ? I18n.t("抄作业")
                : "FucSuperX";
        TextView title = text(barTitle, 18, cTitle, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL);
        tl.leftMargin = dp(68);
        tl.rightMargin = dp(20);
        tl.topMargin = dp(2); // 与系统 OriginUI 顶栏标题基线对齐
        bar.addView(title, tl);

        final FrameLayout barView = bar;
        final View btn = backBtn;
        barView.post(() -> {
            if (barView == bar && !isFinishing() && !isDestroyed()) applyBarMaterial(barView);
        });
        btn.post(() -> {
            if (btn != backBtn || isFinishing() || isDestroyed()) return;
            if (applyButtonGlass(btn)) {
                btn.setBackground(null); // 玻璃成功：去掉实色底（与 OriginUI 一致）
                btn.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View v, Outline o) {
                        o.setOval(0, 0, v.getWidth(), v.getHeight());
                    }
                });
            }
        });
    }

    /**
     * 复刻 OriginUI 顶栏圆形按钮（VToolbarMenuGroupView）的玻璃参数（设置 WLAN 页实测）：
     * setMaterial(409 浅 / 411 深, 1) → 圆角 = 半径 → alpha 1 → FPS 60 → 内描边高光 (-1, 0.6, 0, 1, 1, 3, 0.64)。
     */
    private boolean applyButtonGlass(View v) {
        Class<?> f = float.class, i = int.class;
        try {
            Object r = View.class.getMethod("setMaterial", i, i).invoke(v, dark ? 411 : 409, 1);
            if (!Boolean.TRUE.equals(r)) {
                Log.w(TAG, "button glass: setMaterial returned " + r);
                return false;
            }
        } catch (Throwable t) {
            Log.w(TAG, "button glass unavailable: " + t);
            return false;
        }
        float rad = dp(19);
        tryCall(v, "setMaterialCornerRadius", new Class<?>[]{f, f, f, f}, rad, rad, rad, rad);
        tryCall(v, "setMaterialAlpha", new Class<?>[]{f}, 1f);
        tryCall(v, "setMaterialFPS", new Class<?>[]{i, boolean.class}, 60, true);
        tryCall(v, "setGlassEffectInnerStrokeLight", new Class<?>[]{i, f, f, f, f, i, f}, -1, 0.6f, 0f, 1f, 1f, 3, 0.64f);
        Log.i(TAG, "button glass on (" + (dark ? 411 : 409) + ")");
        return true;
    }

    private static void tryCall(View v, String name, Class<?>[] types, Object... args) {
        try {
            View.class.getMethod(name, types).invoke(v, args);
        } catch (Throwable t) {
            Log.w(TAG, name + ": " + t);
        }
    }

    /** 复刻 VToolbar（AIOS）：setMaterial(0,1) → setMaterialCustomized → setMaterialGradientAdd（底部渐隐）。 */
    private void applyBarMaterial(View barView) {
        boolean ok = false;
        try {
            Method sm = View.class.getMethod("setMaterial", int.class, int.class);
            Object r = sm.invoke(barView, 0, 1);
            ok = !(r instanceof Boolean) || (Boolean) r;
            if (ok) ok = customize(barView);
            if (!ok) { // 回退：普通预设材质 type 2（浅 202 / 深 252）
                r = sm.invoke(barView, dark ? 252 : 202, 1);
                ok = !(r instanceof Boolean) || (Boolean) r;
            }
            if (ok) {
                Bundle g = new Bundle();
                String[] k = {"X0", "X1", "AlphaX0", "AlphaX1", "X2", "X3", "AlphaX2", "AlphaX3",
                        "Y0", "Y1", "AlphaY0", "AlphaY1", "Y2", "Y3", "AlphaY2", "AlphaY3"};
                float[] v = {0, 0, 0, 0, 0, 0, 0, 0, 0.74f, 0.9f, 1.0f, 0.6f, 0.9f, 1.0f, 0.6f, 0.02f};
                for (int i = 0; i < k.length; i++) g.putFloat("gradientAdd" + k[i], v[i]);
                try {
                    View.class.getMethod("setMaterialGradientAdd", Bundle.class).invoke(barView, g);
                } catch (Throwable t) {
                    Log.w(TAG, "bar gradient: " + t);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "bar material unavailable: " + t);
            ok = false;
        }
        Log.i(TAG, "bar material " + (ok ? "on" : "fallback"));
        if (!ok) {
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{withAlpha(cBg, 0xF5), withAlpha(cBg, 0xE6), withAlpha(cBg, 0x00)});
            barView.setBackground(g);
        }
    }

    private static boolean customize(View v) {
        Class<?> f = float.class, i = int.class;
        try { // spaceFeatureVersion > 2
            Method m = View.class.getMethod("setMaterialCustomized", f, f, i, f, i, i, f, i, i, f, i, f, i);
            m.invoke(v, 0.05f, 0.4f, 0, 0f, 0, 0, 0f, 0, 0, 0f, 0, 1.0f, 0);
            return true;
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable t) {
            Log.w(TAG, "customized13: " + t);
            return false;
        }
        try {
            Method m = View.class.getMethod("setMaterialCustomized", f, f, i, f, i, i, f, i, f, i);
            m.invoke(v, 0.05f, 0.4f, 0, 0f, 0, 0, 0f, 0, 1.0f, 0);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "customized10: " + t);
            return false;
        }
    }

    // ---------------- 组件 ----------------

    private void heading(String s, boolean gapAbove) {
        heading(root, s, gapAbove);
    }

    void heading(LinearLayout parent, String s, boolean gapAbove) {
        TextView t = text(s, 13.5f, cHeading, 500);
        t.setAccessibilityHeading(true);
        t.setPadding(dp(24), gapAbove ? dp(22) : dp(4), dp(24), dp(8));
        parent.addView(t);
    }

    private Card card() {
        return card(root);
    }

    Card card(LinearLayout parent) {
        Card c = new Card(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.leftMargin = lp.rightMargin = dp(20);
        parent.addView(c, lp);
        return c;
    }

    PressRow createPressRow() {
        return new PressRow(this);
    }

    Switch createSwitch() {
        return new Switch(this);
    }

    /** 行：按下 200ms 淡入高亮、松开 350ms 淡出（OriginUI vclickdrawable 节奏）。 */
    final class PressRow extends LinearLayout {
        private float a;
        private ValueAnimator an;
        private final Paint p = new Paint();

        PressRow(Context c) {
            super(c);
            setWillNotDraw(false);
        }

        @Override
        public void setPressed(boolean pressed) {
            boolean was = isPressed();
            super.setPressed(pressed);
            if (was == pressed || !isClickable()) return;
            if (an != null) an.cancel();
            an = ValueAnimator.ofFloat(a, pressed ? 1f : 0f).setDuration(pressed ? 200 : 350);
            an.setInterpolator(pressed ? EASE_DOWN : EASE_UP);
            an.addUpdateListener(x -> {
                a = (float) x.getAnimatedValue();
                invalidate();
            });
            an.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (an != null) {
                an.cancel();
                an = null;
            }
            super.onDetachedFromWindow();
        }

        @Override
        public void draw(Canvas c) {
            super.draw(c);
            if (a <= 0f) return;
            p.setColor(cPress);
            p.setAlpha(Math.round(Color.alpha(cPress) * a));
            c.drawRect(0, 0, getWidth(), getHeight(), p);
        }
    }

    final class Card extends LinearLayout {
        private boolean leadingDivider;

        Card(Context ctx) {
            super(ctx);
            setOrientation(VERTICAL);
            GradientDrawable g = new GradientDrawable();
            g.setColor(cCard);
            g.setCornerRadius(dp(14));
            setBackground(g);
            setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            setClipToOutline(true);
        }

        Card group() {
            Card group = new Card(getContext());
            group.setBackground(null);
            group.setClipToOutline(false);
            int count = getChildCount();
            group.leadingDivider = count > 0 && !(getChildAt(count - 1) instanceof TextView);
            addView(group, new LayoutParams(-1, -2));
            return group;
        }

        private void divider() {
            int count = getChildCount();
            if (count == 0) {
                if (!leadingDivider) return;
            } else if (getChildAt(count - 1) instanceof TextView) {
                return;
            }
            View d = new View(getContext());
            d.setBackgroundColor(cDivider);
            LayoutParams lp = new LayoutParams(-1, Math.max(1, dp(0.5f)));
            lp.leftMargin = lp.rightMargin = dp(14);
            addView(d, lp);
        }

        /** 卡片内分组小标题：自动处理上方分隔线，且不在标题与首项间重复画线。 */
        void subhead(String title) {
            divider();
            TextView t = text(title, 13, cAccent, true);
            t.setAccessibilityHeading(true);
            t.setPadding(dp(14), dp(12), dp(14), dp(2));
            addView(t, new LayoutParams(-1, -2));
        }

        /** 无按压态的块：标题（+ 摘要）+ 右侧可选控件，下方由调用方追加内容。 */
        LinearLayout block(String title, String summary, View right) {
            divider();
            LinearLayout box = new LinearLayout(getContext());
            box.setOrientation(VERTICAL);
            box.setPadding(dp(14), dp(13), dp(14), dp(13));
            LinearLayout top = new LinearLayout(getContext());
            top.setOrientation(HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout texts = new LinearLayout(getContext());
            texts.setOrientation(VERTICAL);
            TextView tv = text(title, 16, cTitle, false);
            tv.setLineSpacing(dp(2), 1f);
            texts.addView(tv);
            if (summary != null) {
                TextView s = text(summary, 13, cSummary, false);
                s.setLineSpacing(dp(2), 1f);
                s.setPadding(0, dp(3), 0, 0);
                texts.addView(s);
            }
            top.addView(texts, new LayoutParams(0, -2, 1f));
            if (right != null) {
                LayoutParams rl = new LayoutParams(-2, -2);
                rl.leftMargin = dp(12);
                top.addView(right, rl);
            }
            box.addView(top, new LayoutParams(-1, -2));
            addView(box, new LayoutParams(-1, -2));
            return box;
        }

        TextView row(String title, String summary, View widget, View.OnClickListener click) {
            return row(text(title, 16, cTitle, false), summary, widget, click);
        }

        private TextView row(TextView title, String summary, View widget, View.OnClickListener click) {
            divider();
            PressRow r = new PressRow(getContext());
            r.setOrientation(HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setMinimumHeight(dp(summary == null ? 52 : 68));
            r.setPadding(dp(14), dp(12), dp(14), dp(12));
            LinearLayout texts = new LinearLayout(getContext());
            texts.setOrientation(VERTICAL);
            title.setLineSpacing(dp(2), 1f);
            texts.addView(title);
            TextView summaryView = null;
            if (summary != null) {
                summaryView = text(summary, 13, cSummary, false);
                summaryView.setLineSpacing(dp(2), 1f);
                summaryView.setPadding(0, dp(3), 0, 0);
                texts.addView(summaryView);
            }
            r.addView(texts, new LayoutParams(0, -2, 1f));
            if (widget != null) {
                LayoutParams wl = new LayoutParams(-2, -2);
                wl.leftMargin = dp(12);
                r.addView(widget, wl);
            }
            if (click != null) {
                r.setOnClickListener(click);
            } else {
                r.setClickable(false);
                r.setFocusable(false);
            }
            addView(r, new LayoutParams(-1, -2));
            return summaryView;
        }

        TextView toggle(String title, String summary, String key, String def) {
            return toggle(title, summary, key, def, null);
        }

        TextView toggle(String title, String summary, String key, String def, java.util.function.Consumer<Boolean> onChanged) {
            return toggle(title, summary, () -> flag(key, def), on -> {
                if (!setSetting(key, on ? "1" : "0")) return false;
                if (onChanged != null) onChanged.accept(on);
                return true;
            });
        }

        /** 开关行：读写由调用方提供（如模块界面本地设置），写入失败时开关弹回。 */
        TextView toggle(String title, String summary, java.util.function.BooleanSupplier get,
                        java.util.function.Predicate<Boolean> set) {
            Switch sw = new Switch(getContext());
            sw.setChecked(get.getAsBoolean(), false);
            return row(title, summary, sw, v -> {
                boolean on = !sw.checked;
                sw.setChecked(on, true); // 先动画，写入失败再弹回
                if (!set.test(on)) {
                    sw.setChecked(!on, true);
                    toast(I18n.t(WRITE_FAIL));
                }
            });
        }

        /** 分段滑动选择（参考 pd2425re「应用主题」）：点按或拖动色块切换，选中即写入。 */
        void segmented(String title, String summary, String key, String def, String[] vals, String[] labels) {
            segmented(title, summary, key, def, vals, labels, null);
        }

        void segmented(String title, String summary, String key, String def, String[] vals, String[] labels,
                       java.util.function.Consumer<String> onChanged) {
            LinearLayout box = block(title, summary, null);
            int i = indexOf(vals, Prop.get(key, def).trim());
            if (i < 0) i = Math.max(0, indexOf(vals, def)); // 已移除的旧值改显示默认项
            Segmented s = new Segmented(getContext(), labels, i);
            s.onPick = which -> {
                if (setSetting(key, vals[which])) {
                    if (onChanged != null) onChanged.accept(vals[which]);
                } else {
                    toast(I18n.t(WRITE_FAIL));
                    int current = indexOf(vals, Prop.get(key, def).trim());
                    s.select(current < 0 ? Math.max(0, indexOf(vals, def)) : current, true);
                }
            };
            LayoutParams lp = new LayoutParams(-1, -2);
            lp.topMargin = dp(10);
            box.addView(s, lp);
        }

        /**
         * 滑块：[min, max] 按 step 取值；allowDefault 时最左端额外一格表示「默认」（写入 -1）。
         * 拖动中节流写入（远程偏好模式），松手写入最终值；点按右侧数值胶囊恢复 def。
         */
        void slider(String title, String summary, String key, String def, float min, float max, float step,
                    boolean allowDefault, int decimals) {
            slider(title, summary, key, def, min, max, step, allowDefault, decimals, null, null);
        }

        void slider(String title, String summary, String key, String def, float min, float max, float step,
                    boolean allowDefault, int decimals, String unit) {
            slider(title, summary, key, def, min, max, step, allowDefault, decimals, unit, null);
        }

        void slider(String title, String summary, String key, String def, float min, float max, float step,
                    boolean allowDefault, int decimals, String unit,
                    java.util.function.Function<Float, String> dynamicSummary) {
            TextView val = text("", 13.5f, cSummary, 500);
            val.setGravity(Gravity.CENTER);
            val.setSingleLine(true);
            val.setMinWidth(dp(48));
            val.setPadding(dp(10), dp(4), dp(10), dp(4));
            val.setContentDescription(I18n.t("点按恢复默认值"));
            GradientDrawable valBg = new GradientDrawable();
            valBg.setCornerRadius(dp(8));
            val.setBackground(valBg);
            LinearLayout box = block(title, dynamicSummary != null ? "" : summary, val);
            box.setPadding(dp(14), dp(13), dp(14), dp(9));
            TextView summaryView = null;
            if (dynamicSummary != null) {
                LinearLayout top = (LinearLayout) box.getChildAt(0);
                LinearLayout texts = (LinearLayout) top.getChildAt(0);
                if (texts.getChildCount() > 1 && texts.getChildAt(1) instanceof TextView) {
                    summaryView = (TextView) texts.getChildAt(1);
                }
            }
            final TextView dynSummaryView = summaryView;
            Slider s = new Slider(getContext());
            final int n = Math.max(1, Math.round((max - min) / step)), off = allowDefault ? 1 : 0;
            s.max = n + off;
            java.util.function.IntFunction<String> raw = idx -> {
                if (allowDefault && idx == 0) return "-1";
                float v = min + (idx - off) * step;
                return decimals == 0 ? String.valueOf(Math.round(v))
                        : String.format(java.util.Locale.US, "%." + decimals + "f", v);
            };
            java.util.function.ToIntFunction<String> toIdx = str -> {
                float v;
                try {
                    v = Float.parseFloat(str.trim());
                    if (!Float.isFinite(v)) v = Float.parseFloat(def);
                } catch (Throwable t) {
                    v = Float.parseFloat(def);
                }
                if (allowDefault && v < 0) return 0;
                if (!allowDefault && min >= 0f && v < 0f) v = Float.parseFloat(def);
                return off + Math.max(0, Math.min(n, Math.round((v - min) / step)));
            };
            final int defIdx = toIdx.applyAsInt(def);
            final String defaultLabel = I18n.t("默认");
            final String suffix = unit == null ? "" : unit;
            java.util.function.IntFunction<String> label = idx -> allowDefault && idx == 0
                    ? defaultLabel : raw.apply(idx) + suffix;
            java.util.function.IntConsumer paintVal = idx -> {
                val.setText(label.apply(idx));
                boolean modified = idx != defIdx;
                val.setTextColor(modified ? cAccent : cSummary);
                valBg.setColor(modified ? withAlpha(cAccent, dark ? 0x2E : 0x1A) : cTrackOff);
                if (dynSummaryView != null) {
                    float cur = allowDefault && idx == 0 ? -1f : min + (idx - off) * step;
                    String text = dynamicSummary.apply(cur);
                    if (text == null || text.isEmpty()) {
                        dynSummaryView.setVisibility(View.GONE);
                    } else {
                        dynSummaryView.setVisibility(View.VISIBLE);
                        dynSummaryView.setText(text);
                    }
                }
            };
            final String[] last = {null};
            final long[] lastAt = {0};
            s.setIndex(toIdx.applyAsInt(Prop.get(key, def)));
            last[0] = raw.apply(s.index);
            paintVal.accept(s.index);
            s.onChange = (idx, fin) -> {
                paintVal.accept(idx);
                String v = raw.apply(idx);
                long now = android.os.SystemClock.uptimeMillis();
                if (v.equals(last[0]) || (!fin && (!Prop.remote() || now - lastAt[0] < 100))) return;
                lastAt[0] = now;
                if (setSetting(key, v)) {
                    last[0] = v;
                } else if (fin) {
                    toast(I18n.t(WRITE_FAIL));
                }
            };
            val.setOnClickListener(v -> {
                if (s.index == defIdx) return;
                v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                s.setIndex(defIdx);
                s.onChange.accept(s.index, true);
            });
            LayoutParams lp = new LayoutParams(-1, -2);
            lp.topMargin = dp(6);
            box.addView(s, lp);
        }

        /** 单选：右侧显示当前项，点按弹出列表。 */
        TextView choice(String title, String summary, String key, String def, String[] vals, String[] labels) {
            TextView label = text(title, 16, cTitle, false);
            TextView val = valueText();
            int i = indexOf(vals, Prop.get(key, def).trim());
            if (i < 0) i = Math.max(0, indexOf(vals, def));
            final int[] sel = {i};
            val.setText(labels[i]);
            row(label, summary, withChevron(val), v -> new DialogBuilder()
                    .setTitle(label.getText().toString())
                    .setSingleChoiceItems(labels, sel[0], (dlg, which) -> {
                        if (setSetting(key, vals[which])) {
                            sel[0] = which;
                            val.setText(labels[which]);
                        } else {
                            toast(I18n.t(WRITE_FAIL));
                        }
                        dlg.dismiss();
                    })
                    .setNegativeButton(I18n.t("取消"), null)
                    .show());
            return label;
        }

        /** 字体卡片：横向滑动，每张用对应字体显示「09:41」，点按立即生效。 */
        void fontCards(String title, String summary, String key, String def, String[] vals, String[] labels) {
            LinearLayout box = block(title, summary, null);
            android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(getContext());
            hs.setHorizontalScrollBarEnabled(false);
            hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
            LinearLayout strip = new LinearLayout(getContext());
            strip.setOrientation(HORIZONTAL);
            hs.addView(strip);
            int sel = indexOf(vals, Prop.get(key, def).trim());
            if (sel < 0) sel = Math.max(0, indexOf(vals, def));
            final int[] cur = {sel};
            final View[] cards = new View[vals.length];
            final TextView[] labelViews = new TextView[vals.length];
            for (int i = 0; i < vals.length; i++) {
                LinearLayout cd = new LinearLayout(getContext());
                cd.setOrientation(VERTICAL);
                cd.setGravity(Gravity.CENTER);
                cd.setPadding(dp(10), dp(8), dp(10), dp(8));
                cd.setMinimumWidth(dp(94));
                // 按数字实际轮廓居中绘制：HA 系列字体自带行高远大于数字，用 TextView 会把数字顶出卡片、名字被挤掉
                GlyphPreview pv = new GlyphPreview(getContext(), "09:41", previewFace(vals[i]), cTitle);
                cd.addView(pv, new LayoutParams(-2, dp(32)));
                TextView lb = text(labels[i], 12, cSummary, false);
                lb.setSingleLine(true);
                lb.setEllipsize(android.text.TextUtils.TruncateAt.END);
                lb.setMaxWidth(dp(120));
                LayoutParams ll = new LayoutParams(-2, -2);
                ll.topMargin = dp(6);
                cd.addView(lb, ll);
                final int idx = i;
                cd.setOnClickListener(v -> {
                    if (cur[0] == idx) return;
                    if (!setSetting(key, vals[idx])) {
                        toast(I18n.t(WRITE_FAIL));
                        return;
                    }
                    cur[0] = idx;
                    for (int j = 0; j < cards.length; j++) paintFontCard(cards[j], labelViews[j], j == idx);
                });
                cards[i] = cd;
                labelViews[i] = lb;
                paintFontCard(cd, lb, i == sel);
                LayoutParams lp = new LayoutParams(-2, dp(80));
                if (i > 0) lp.leftMargin = dp(8);
                strip.addView(cd, lp);
            }
            LayoutParams lp = new LayoutParams(-1, -2);
            lp.topMargin = dp(10);
            box.addView(hs, lp);
            if (cards.length > 0 && cur[0] >= 0 && cur[0] < cards.length) {
                hs.post(() -> hs.scrollTo(Math.max(0, cards[cur[0]].getLeft() - dp(40)), 0));
            }
        }

        /** 跳转行：标题 + 摘要 + 右箭头。 */
        void link(String title, String summary, Runnable go) {
            row(title, summary, withChevron(null), v -> go.run());
        }

        /** 跳转行并返回摘要 TextView，便于联动刷新摘要。 */
        TextView linkSummary(String title, String summary, Runnable go) {
            return row(title, summary, withChevron(null), v -> go.run());
        }

        /** 警示操作行（如清除参数包 / 清除自选图片）：红色标题 + 摘要 + 右箭头。 */
        void dangerLink(String title, String summary, Runnable go) {
            row(text(title, 16, cDanger, false), summary, withChevron(null), v -> go.run());
        }
    }

    static final String[] CLOCK_FONT_VALUES = {
            "sys", "lock", "vivoSansClockVF", "vivoSansClock-Bold", "vivoSansClock-Light",
            "vivoSansClockHAVF-OS7", "vivoSansClockHASerifVF-OS7", "vivoSansClockHASquareVF",
            "vivoSansClockRoundedVF", "vivoSansClockSerifVF", "vivoSansClockSlabVF",
            "vivoSansClockStencilVF", "vivoSansClockInlineVF", "vivoSansClockSilkVF",
            "vivoSansCondVF", "vivoSansCompVF"
    };

    static String[] clockFontLabels() {
        return new String[]{
                I18n.t("系统默认"), I18n.t("跟随锁屏"), I18n.t("时钟 常规"), I18n.t("时钟 粗体"), I18n.t("时钟 细体"),
                "HA", I18n.t("HA 衬线"), I18n.t("HA 方形"), I18n.t("圆体"), I18n.t("衬线"), I18n.t("粗衬线"),
                I18n.t("镂空"), I18n.t("内线"), I18n.t("丝线"), I18n.t("窄体"), I18n.t("紧凑")
        };
    }

    /** 只按字形轮廓排版的预览文字，任何字体都在固定高度内居中。 */
    final class GlyphPreview extends View {
        private final String s;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Rect b = new android.graphics.Rect();

        GlyphPreview(Context c, String s, Typeface tf, int color) {
            this(c, s, tf, color, 26f);
        }

        GlyphPreview(Context c, String s, Typeface tf, int color, float sp) {
            super(c);
            this.s = s;
            p.setColor(color);
            p.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, sp,
                    getResources().getDisplayMetrics()));
            if (tf != null) p.setTypeface(tf);
            p.getTextBounds(s, 0, s.length(), b);
        }

        @Override
        protected void onMeasure(int w, int h) {
            int want = (int) Math.ceil(Math.max(p.measureText(s), b.width())) + dp(2);
            setMeasuredDimension(resolveSize(want, w), resolveSize(b.height() + dp(2), h));
        }

        @Override
        protected void onDraw(Canvas c) {
            float x = (getWidth() - p.measureText(s)) / 2f;
            float y = getHeight() / 2f - (b.top + b.bottom) / 2f;
            c.drawText(s, x, y, p);
        }
    }

    private void paintFontCard(View v, TextView label, boolean on) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(on ? withAlpha(cAccent, 0x1F) : cCircle);
        g.setCornerRadius(dp(12));
        g.setStroke(on ? dp(1.5f) : Math.max(1, dp(0.5f)), on ? cAccent : cDivider);
        v.setBackground(g);
        if (label != null) {
            label.setTextColor(on ? cAccent : cSummary);
            label.setTypeface(on ? Typeface.create(Typeface.DEFAULT, 600, false) : Typeface.DEFAULT);
        }
    }

    private static final java.util.Map<String, Typeface> PREVIEW = new java.util.HashMap<>();

    /** 预览用字体，直接读 /system/fonts；系统默认 / 跟随锁屏返回 null（用默认字体）。 */
    static Typeface previewFace(String name) {
        if (name == null || !name.matches("[A-Za-z0-9_.-]+") || "sys".equals(name) || "lock".equals(name)) return null;
        if (PREVIEW.containsKey(name)) return PREVIEW.get(name);
        Typeface tf = null;
        java.io.File f = new java.io.File("/system/fonts/" + (name.endsWith(".ttf") ? name : name + ".ttf"));
        try {
            if (f.isFile()) tf = new Typeface.Builder(f).build();
        } catch (Throwable ignored) {
        }
        PREVIEW.put(name, tf);
        return tf;
    }

    TextView valueText() {
        TextView t = text("", 14.5f, cSummary, false);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setMaxWidth(dp(148));
        t.setGravity(Gravity.END);
        return t;
    }

    View withChevron(View value) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        if (value != null) l.addView(value);
        View chev = new View(this) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override
            protected void onDraw(Canvas c) {
                p.setColor(cChevron);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(1.5f));
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
                float w = getWidth(), h = getHeight(), s = dp(3.5f);
                float cx = w / 2f + s / 2f, cy = h / 2f;
                c.drawLine(cx - s, cy - s * 1.8f, cx, cy, p);
                c.drawLine(cx, cy, cx - s, cy + s * 1.8f, p);
            }
        };
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(10), dp(24));
        lp.leftMargin = dp(6);
        l.addView(chev, lp);
        return l;
    }

    private void pressScale(View v) {
        v.setOnTouchListener((x, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                x.animate().scaleX(0.9f).scaleY(0.9f).setDuration(200).setInterpolator(EASE_DOWN).start();
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                x.animate().scaleX(1f).scaleY(1f).setDuration(350).setInterpolator(EASE_UP).start();
            }
            return false;
        });
    }

    /** OS7 开关：细轨道 + 白色圆钮（开：强调色描边环 / 关：灰色描边环），带过渡动画。 */
    final class Switch extends View {
        boolean checked;
        float pos;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private ValueAnimator anim;

        Switch(Context c) {
            super(c);
            setClickable(false);
            setFocusable(false);
            setLayerType(LAYER_TYPE_SOFTWARE, null); // 圆钮阴影
        }

        void setChecked(boolean on, boolean animate) {
            checked = on;
            if (anim != null) anim.cancel();
            if (!animate) {
                pos = on ? 1 : 0;
                invalidate();
                return;
            }
            anim = ValueAnimator.ofFloat(pos, on ? 1 : 0).setDuration(300);
            anim.setInterpolator(EASE_SWITCH);
            anim.addUpdateListener(a -> {
                pos = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(dp(46), dp(30));
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            return false;
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float knob = dp(24), th = dp(16), pad = dp(2);
            float cy = h / 2f;
            // 轨道
            r.set(pad + dp(2), cy - th / 2f, w - pad - dp(2), cy + th / 2f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(blend(cTrackOff, withAlpha(cAccent, 0x4D), pos));
            c.drawRoundRect(r, th / 2f, th / 2f, p);
            // 圆钮
            float x = pad + knob / 2f + (w - pad * 2 - knob) * pos;
            p.setColor(0xFFFFFFFF);
            p.setShadowLayer(dp(2f), 0, dp(0.5f), 0x33000000);
            c.drawCircle(x, cy, knob / 2f, p);
            p.clearShadowLayer();
            p.setStyle(Paint.Style.STROKE);
            float ring = dp(2.5f);
            p.setStrokeWidth(ring);
            p.setColor(blend(cRingOff, cAccent, pos));
            c.drawCircle(x, cy, knob / 2f - ring / 2f, p);
        }
    }

    /** 分段选择：灰色圆角轨道 + 强调色圆角色块，色块可拖动，松手吸附到最近一段，切换带动画。 */
    private final class Segmented extends View {
        final String[] labels;
        int sel;
        float pos;
        java.util.function.IntConsumer onPick;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final int slop;
        private ValueAnimator an;
        private float downX, grab;
        private boolean dragging;

        Segmented(Context c, String[] labels, int sel) {
            super(c);
            this.labels = labels;
            this.sel = sel;
            this.pos = sel;
            slop = android.view.ViewConfiguration.get(c).getScaledTouchSlop();
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, labels.length >= 4 ? 14 : 15,
                    getResources().getDisplayMetrics()));
        }

        @Override
        protected void onDetachedFromWindow() {
            if (an != null) {
                an.cancel();
                an = null;
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), dp(44));
        }

        private float inset() {
            return dp(4);
        }

        private float segW() {
            return labels.length == 0 ? 0f : (getWidth() - inset() * 2) / labels.length;
        }

        void select(int i, boolean animate) {
            sel = i;
            if (an != null) an.cancel();
            if (!animate) {
                pos = i;
                invalidate();
                return;
            }
            an = ValueAnimator.ofFloat(pos, i).setDuration(320);
            an.setInterpolator(EASE_SWITCH);
            an.addUpdateListener(a -> {
                pos = (float) a.getAnimatedValue();
                invalidate();
            });
            an.start();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), in = inset(), sw = segW();
            if (labels.length == 0 || sw <= 0f) return;
            p.setStyle(Paint.Style.FILL);
            r.set(0, 0, w, h);
            p.setColor(cTrackOff);
            c.drawRoundRect(r, dp(14), dp(14), p);
            float l = in + sw * pos;
            r.set(l, in, l + sw, h - in);
            p.setColor(cAccent);
            c.drawRoundRect(r, dp(10), dp(10), p);
            float baseSp = labels.length >= 4 ? 14f : 15f;
            float baseSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, baseSp, getResources().getDisplayMetrics());
            float minSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, getResources().getDisplayMetrics());
            float maxTextW = Math.max(1f, sw - dp(8));
            p.setTextSize(baseSize);
            p.setFakeBoldText(true);
            float widest = 0f;
            for (String lb : labels) widest = Math.max(widest, p.measureText(lb));
            if (widest > maxTextW) {
                p.setTextSize(Math.max(minSize, baseSize * (maxTextW / widest)));
            }
            Paint.FontMetrics fm = p.getFontMetrics();
            float base = h / 2f - (fm.ascent + fm.descent) / 2f;
            for (int i = 0; i < labels.length; i++) {
                float t = Math.max(0f, 1f - Math.abs(pos - i));
                p.setColor(blend(cTitle, 0xFFFFFFFF, t));
                p.setFakeBoldText(t > 0.5f);
                c.drawText(labels[i], in + sw * (i + 0.5f), base, p);
            }
            p.setFakeBoldText(false);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), in = inset(), sw = segW();
            int n = labels.length;
            if (n == 0 || sw <= 0f) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    downX = x;
                    dragging = false;
                    float pl = in + sw * pos;
                    grab = (x >= pl && x <= pl + sw) ? x - pl : -1;
                    if (grab >= 0) {
                        if (an != null) an.cancel();
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE:
                    if (grab >= 0 && (dragging || Math.abs(x - downX) > slop)) {
                        dragging = true;
                        pos = Math.max(0f, Math.min(n - 1, (x - grab - in) / sw));
                        invalidate();
                    }
                    return true;
                case MotionEvent.ACTION_UP: {
                    int i = dragging ? Math.round(pos) : Math.max(0, Math.min(n - 1, (int) ((x - in) / sw)));
                    dragging = false;
                    boolean changed = i != sel;
                    select(i, true);
                    if (changed) {
                        playSoundEffect(android.view.SoundEffectConstants.CLICK);
                        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                        if (onPick != null) onPick.accept(i);
                    }
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    select(sel, true);
                    return true;
            }
            return false;
        }
    }

    /** 滑块：圆角轨道 + 强调色进度 + 与开关同款圆钮；水平拖动时接管触摸，竖向滑动交给列表。 */
    private final class Slider extends View {
        int max = 100, index;
        java.util.function.BiConsumer<Integer, Boolean> onChange;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final int slop;
        private float downX, downY;
        private boolean dragging;

        Slider(Context c) {
            super(c);
            slop = android.view.ViewConfiguration.get(c).getScaledTouchSlop();
            setLayerType(LAYER_TYPE_SOFTWARE, null); // 圆钮阴影
        }

        void setIndex(int i) {
            index = Math.max(0, Math.min(max, i));
            invalidate();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), dp(36));
        }

        private float left() {
            return dp(12);
        }

        private float right() {
            return getWidth() - dp(12);
        }

        @Override
        protected void onDraw(Canvas c) {
            float h = getHeight(), cy = h / 2f, th = dp(6), l = left(), rt = right();
            float x = l + (rt - l) * (max == 0 ? 0 : index / (float) max);
            p.setStyle(Paint.Style.FILL);
            r.set(l, cy - th / 2f, rt, cy + th / 2f);
            p.setColor(cTrackOff);
            c.drawRoundRect(r, th / 2f, th / 2f, p);
            r.set(l, cy - th / 2f, Math.max(l + th, x), cy + th / 2f);
            p.setColor(cAccent);
            c.drawRoundRect(r, th / 2f, th / 2f, p);
            float knob = dp(22);
            p.setColor(0xFFFFFFFF);
            p.setShadowLayer(dp(2f), 0, dp(0.5f), 0x33000000);
            c.drawCircle(x, cy, knob / 2f, p);
            p.clearShadowLayer();
            p.setStyle(Paint.Style.STROKE);
            float ring = dp(2.5f);
            p.setStrokeWidth(ring);
            p.setColor(cAccent);
            c.drawCircle(x, cy, knob / 2f - ring / 2f, p);
        }

        private void update(float x, boolean fin) {
            float l = left(), rt = right();
            if (rt <= l) return;
            int i = Math.round(Math.max(0f, Math.min(1f, (x - l) / (rt - l))) * max);
            boolean changed = i != index;
            index = i;
            if (changed) {
                invalidate();
                performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            }
            if ((changed || fin) && onChange != null) onChange.accept(i, fin);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = x;
                    downY = y;
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging) {
                        float dx = Math.abs(x - downX), dy = Math.abs(y - downY);
                        if (dx > slop && dx > dy) {
                            dragging = true;
                            getParent().requestDisallowInterceptTouchEvent(true);
                        } else {
                            return true; // 竖向滑动由 ScrollView 拦截
                        }
                    }
                    update(x, false);
                    return true;
                case MotionEvent.ACTION_UP:
                    if (dragging || Math.abs(x - downX) <= slop) update(x, true);
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (dragging && onChange != null) onChange.accept(index, true);
                    dragging = false;
                    return true;
            }
            return false;
        }
    }

    // ---------------- 工具 ----------------

    TextView text(String s, float sp, int color, boolean bold) {
        return text(s, sp, color, bold ? 700 : 400);
    }

    private TextView text(String s, float sp, int color, int weight) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if (weight != 400) t.setTypeface(Typeface.create(Typeface.DEFAULT, weight, false));
        return t;
    }

    int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    int pressColor() {
        return cPress;
    }

    // ---------------- 关于 / 检查更新 ----------------
    static final String REPO = "LuZe0y/FucSuperX";
    static final String COOLAPK_UID = "912067";
    /** 国内加速镜像，按顺序竞速，最后直连 GitHub。 */
    private static final String[] MIRRORS = {"https://gh-proxy.org/", "https://v4.gh-proxy.org/", "https://cdn.gh-proxy.org/", ""};
    private static final String ACTION_INSTALL = "io.github.luze0y.fucsuperx.INSTALL_STATUS";
    private volatile boolean checking;
    private TextView updVer; // 当前页面上「检查更新」右侧的版本号（重建页面后会换成新的 View）
    /** 模块界面本地设置（不需要 LSPosed 服务）：自动检查更新开关与上次自动检查时间。 */
    private static final String K_AUTO = "auto_update", K_LAST = "last_auto_check";
    private static final long AUTO_INTERVAL = 6 * 3600_000L;
    private android.content.BroadcastReceiver installRx;

    private void buildAbout() {
        heading(I18n.t("关于"), true);
        Card c = card();
        TextView author = valueText();
        author.setText(I18n.t("陈破孩"));
        c.row(I18n.t("作者"), I18n.f("酷安 · coolapk.com/u/%s", COOLAPK_UID), withChevron(author), v -> openCoolapk());
        c.link(I18n.t("GitHub 仓库"), "github.com/" + REPO, () -> openBrowser("https://github.com/" + REPO));
        TextView ver = valueText();
        ver.setText(checking ? I18n.t("检查中…") : curVersion());
        updVer = ver;
        c.row(I18n.t("检查更新"), I18n.t("检查新版本并镜像下载"), withChevron(ver), v -> checkUpdate(false));
        c.toggle(I18n.t("自动检查更新"), I18n.t("进入主页时静默检查，每 6 小时最多一次"),
                () -> ui().getBoolean(K_AUTO, true), on -> ui().edit().putBoolean(K_AUTO, on).commit());
    }

    private android.content.SharedPreferences ui() {
        return getSharedPreferences("ui", MODE_PRIVATE);
    }

    /** 进入模块主页时自动检查一次更新：距上次自动检查不足 6 小时则跳过；静默进行，只在有新版本时弹窗。 */
    private void maybeAutoCheck() {
        if (!isMainPage()) return;
        android.content.SharedPreferences sp = ui();
        if (!sp.getBoolean(K_AUTO, true)) return;
        long now = System.currentTimeMillis(), last = sp.getLong(K_LAST, 0);
        if (last > 0 && now >= last && now - last < AUTO_INTERVAL) return; // now < last：系统时间被往回调过，照常检查
        sp.edit().putLong(K_LAST, now).apply();
        Log.i(TAG, "auto update check");
        checkUpdate(true);
    }

    // ---------------- 对话框：复刻 OriginUI（系统设置「关于手机 → 修改设备名称」）----------------

    /** 对话框卡片的圆角（系统实测 112px @ 560dpi）。 */
    private static final int DLG_RADIUS = 32;

    /**
     * OriginUI 对话框（VCustomRoundRectLayout）：居中圆角卡片 + 液态玻璃材质，标题居中，按钮为整行胶囊纵向排列，
     * 主按钮蓝底在上。卡片为液态玻璃材质 + 半透明底色（见 GlassCard）。
     * 系统不支持材质时退回实色圆角卡片。用法与 AlertDialog.Builder 相同。
     */
    final class DialogBuilder {
        CharSequence title, message;
        View view;
        CharSequence[] items;
        boolean single;
        int checked = -1;
        android.content.DialogInterface.OnClickListener itemClick;
        final CharSequence[] btn = new CharSequence[3]; // 0 确定（主按钮）1 中性 2 取消
        final android.content.DialogInterface.OnClickListener[] btnClick = new android.content.DialogInterface.OnClickListener[3];
        boolean cancelable = true;

        DialogBuilder setTitle(CharSequence t) {
            title = t;
            return this;
        }

        DialogBuilder setMessage(CharSequence m) {
            message = m;
            return this;
        }

        DialogBuilder setView(View v) {
            view = v;
            return this;
        }

        DialogBuilder setItems(CharSequence[] it, android.content.DialogInterface.OnClickListener l) {
            items = it;
            itemClick = l;
            single = false;
            return this;
        }

        DialogBuilder setSingleChoiceItems(CharSequence[] it, int sel, android.content.DialogInterface.OnClickListener l) {
            items = it;
            checked = sel;
            itemClick = l;
            single = true;
            return this;
        }

        DialogBuilder setPositiveButton(CharSequence t, android.content.DialogInterface.OnClickListener l) {
            btn[0] = t;
            btnClick[0] = l;
            return this;
        }

        DialogBuilder setNeutralButton(CharSequence t, android.content.DialogInterface.OnClickListener l) {
            btn[1] = t;
            btnClick[1] = l;
            return this;
        }

        DialogBuilder setNegativeButton(CharSequence t, android.content.DialogInterface.OnClickListener l) {
            btn[2] = t;
            btnClick[2] = l;
            return this;
        }

        DialogBuilder setCancelable(boolean c) {
            cancelable = c;
            return this;
        }

        GlassDialog create() {
            return new GlassDialog(this);
        }

        GlassDialog show() {
            GlassDialog d = create();
            d.show();
            return d;
        }
    }

    /** 当前显示的对话框（后打开的在后面）；返回键先关闭最上面的。 */
    private final java.util.ArrayList<GlassDialog> openDialogs = new java.util.ArrayList<>();

    @Override
    public void onBackPressed() {
        if (!openDialogs.isEmpty()) {
            GlassDialog d = openDialogs.get(openDialogs.size() - 1);
            if (d.cancelable) d.cancel();
            return;
        }
        super.onBackPressed();
    }

    /**
     * 对话框画在本页窗口里（加到 DecorView 上的遮罩层 + 卡片），而不是单独的 Dialog 窗口：
     * 液态玻璃材质在独立的对话框窗口里采样不到下层内容（实测整张卡片透明），在本窗口内与顶栏、按钮一样正常。
     */
    final class GlassDialog implements android.content.DialogInterface {
        final boolean cancelable;
        private final FrameLayout root;
        private final View scrim;
        private final GlassCard card;
        private final android.widget.EditText edit;
        private TextView msg;
        private boolean shown, gone;

        GlassDialog(DialogBuilder b) {
            cancelable = b.cancelable;
            Context c = SettingsActivity.this;
            boolean anyBtn = b.btn[0] != null || b.btn[1] != null || b.btn[2] != null;

            LinearLayout body = new LinearLayout(c);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(0, dp(26), 0, anyBtn ? 0 : dp(16));
            if (b.title != null) {
                TextView t = text(b.title.toString(), 19, cTitle, true);
                t.setGravity(Gravity.CENTER_HORIZONTAL);
                t.setLineSpacing(dp(2), 1f);
                body.addView(t, margins(-1, dp(24), 0, dp(24), 0));
            }
            if (b.message != null) {
                msg = text(b.message.toString(), 15.5f, cTitle, false);
                msg.setLineSpacing(dp(3), 1f);
                body.addView(msg, margins(-1, dp(24), b.title != null ? dp(16) : 0, dp(24), 0));
                msg.post(() -> { // 单行居中，多行左对齐（与 OriginUI 一致）
                    if (msg.getLineCount() <= 1) msg.setGravity(Gravity.CENTER_HORIZONTAL);
                });
            }
            if (b.view != null) {
                body.addView(b.view, margins(-1, dp(24), b.title != null || b.message != null ? dp(14) : 0, dp(24), 0));
            }
            if (b.items != null) addItems(body, b);

            ScrollView sv = new ScrollView(c) {
                @Override
                protected void onMeasure(int w, int h) {
                    int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.6f);
                    int lim = MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED ? maxH : Math.min(maxH, MeasureSpec.getSize(h));
                    super.onMeasure(w, MeasureSpec.makeMeasureSpec(lim, MeasureSpec.AT_MOST));
                }
            };
            sv.setVerticalScrollBarEnabled(false);
            sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            sv.addView(body);

            card = new GlassCard(c);
            card.addView(sv, new LinearLayout.LayoutParams(-1, -2, 1f)); // 空间不够（如弹出键盘）时内容区收缩、按钮保持可见
            if (anyBtn) {
                LinearLayout bar = new LinearLayout(c);
                bar.setOrientation(LinearLayout.VERTICAL);
                bar.setPadding(dp(20), dp(22), dp(20), dp(20));
                boolean first = true;
                for (int k = 0; k < 3; k++) {
                    if (b.btn[k] == null) continue;
                    final int which = k == 0 ? BUTTON_POSITIVE : k == 1 ? BUTTON_NEUTRAL : BUTTON_NEGATIVE;
                    final android.content.DialogInterface.OnClickListener l = b.btnClick[k];
                    TextView p = pill(b.btn[k], k == 0);
                    p.setOnClickListener(v -> {
                        if (gone) return;
                        if (l != null) l.onClick(this, which);
                        dismiss();
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(46));
                    if (!first) lp.topMargin = dp(10);
                    first = false;
                    bar.addView(p, lp);
                }
                card.addView(bar, new LinearLayout.LayoutParams(-1, -2));
            }
            card.setClickable(true);

            root = new FrameLayout(c);
            root.setClickable(true); // 对话框打开时吞掉下层页面的触摸
            scrim = new View(c);
            scrim.setBackgroundColor(dark ? 0x99000000 : 0x4D000000);
            scrim.setOnClickListener(v -> {
                if (cancelable) cancel();
            });
            root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
            FrameLayout slot = new FrameLayout(c);
            slot.setClipToPadding(false);
            FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
            cl.setMargins(dp(28), dp(24), dp(28), dp(24));
            slot.addView(card, cl);
            root.addView(slot, new FrameLayout.LayoutParams(-1, -1));
            root.setOnApplyWindowInsetsListener((v, in) -> {
                // 用安全区容器 padding 避开状态栏、刘海、导航栏与输入法，
                // 避免 FrameLayout 在 Gravity.CENTER + 不对称上下 margin 时按 (topMargin - bottomMargin) 过度上移把弹窗顶出屏幕。
                android.graphics.Insets s = in.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                slot.setPadding(s.left, s.top, s.right, s.bottom);
                int vm = dp(in.isVisible(WindowInsets.Type.ime()) ? 16 : 24);
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) card.getLayoutParams();
                if (lp.topMargin != vm || lp.bottomMargin != vm) {
                    lp.topMargin = vm;
                    lp.bottomMargin = vm;
                    card.setLayoutParams(lp);
                }
                card.invalidate();
                return in;
            });
            edit = findEdit(b.view);
        }

        void show() {
            if (shown || isFinishing() || isDestroyed()) return;
            shown = true;
            android.view.ViewGroup decor = (android.view.ViewGroup) getWindow().getDecorView();
            decor.addView(root, new FrameLayout.LayoutParams(-1, -1));
            openDialogs.add(this);
            statusBarProtection.interact();
            root.requestApplyInsets();
            scrim.setAlpha(0f);
            scrim.animate().alpha(1f).setDuration(250).start();
            card.setAlpha(0f);
            card.setScaleX(0.9f);
            card.setScaleY(0.9f);
            card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(EASE_SWITCH).start();
            if (edit != null) {
                getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
                edit.requestFocus();
                edit.postDelayed(() -> {
                    if (gone || isFinishing() || isDestroyed()) return;
                    android.view.inputmethod.InputMethodManager imm =
                            getSystemService(android.view.inputmethod.InputMethodManager.class);
                    if (imm != null) imm.showSoftInput(edit, 0);
                }, 200);
            }
        }

        void destroyImmediate() {
            gone = true;
            scrim.animate().cancel();
            card.animate().cancel();
            android.view.ViewParent par = root.getParent();
            if (par instanceof android.view.ViewGroup) ((android.view.ViewGroup) par).removeView(root);
        }

        @Override
        public void dismiss() {
            if (!shown || gone) return;
            gone = true;
            openDialogs.remove(this);
            statusBarProtection.interact();
            if (edit != null) {
                android.view.inputmethod.InputMethodManager imm =
                        getSystemService(android.view.inputmethod.InputMethodManager.class);
                if (imm != null) imm.hideSoftInputFromWindow(edit.getWindowToken(), 0);
                edit.clearFocus();
            }
            scrim.animate().alpha(0f).setDuration(200).start();
            card.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(200).setInterpolator(EASE_UP)
                    .withEndAction(() -> {
                        android.view.ViewParent par = root.getParent();
                        if (par instanceof android.view.ViewGroup) ((android.view.ViewGroup) par).removeView(root);
                    }).start();
        }

        @Override
        public void cancel() {
            dismiss();
        }

        void setMessage(CharSequence m) {
            if (msg != null) msg.setText(m);
        }

        /** 列表项：整行可点，按下时圆角高亮；单选时选中项为强调色并带对勾。 */
        private void addItems(LinearLayout body, DialogBuilder b) {
            Context c = SettingsActivity.this;
            LinearLayout list = new LinearLayout(c);
            list.setOrientation(LinearLayout.VERTICAL);
            final TextView[] labels = new TextView[b.items.length];
            final TextView[] checks = new TextView[b.items.length];
            for (int i = 0; i < b.items.length; i++) {
                final int which = i;
                LinearLayout row = new LinearLayout(c);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(50));
                row.setPadding(dp(16), dp(6), dp(16), dp(6));
                android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
                GradientDrawable pressed = new GradientDrawable();
                pressed.setCornerRadius(dp(14));
                pressed.setColor(cPress);
                sl.addState(new int[]{android.R.attr.state_pressed}, pressed);
                sl.addState(new int[0], new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
                row.setBackground(sl);
                TextView t = text(b.items[i].toString(), 16, cTitle, false);
                row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
                labels[i] = t;
                if (b.single) {
                    TextView ck = text("✓", 17, cAccent, true);
                    LinearLayout.LayoutParams ckl = new LinearLayout.LayoutParams(-2, -2);
                    ckl.leftMargin = dp(12);
                    row.addView(ck, ckl);
                    checks[i] = ck;
                }
                row.setOnClickListener(v -> {
                    if (gone) return;
                    if (b.single) {
                        for (int k = 0; k < labels.length; k++) mark(labels[k], checks[k], k == which);
                        if (b.itemClick != null) b.itemClick.onClick(this, which);
                    } else {
                        if (b.itemClick != null) b.itemClick.onClick(this, which);
                        dismiss();
                    }
                });
                if (b.single) mark(t, checks[i], i == b.checked);
                list.addView(row, margins(-1, dp(12), 0, dp(12), 0));
            }
            body.addView(list, margins(-1, 0, b.title != null || b.message != null ? dp(14) : 0, 0, 0));
        }

        private void mark(TextView label, TextView check, boolean on) {
            label.setTextColor(on ? cAccent : cTitle);
            if (check != null) check.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        }

        /** 整行胶囊按钮；按下时轻微缩小变淡。 */
        private TextView pill(CharSequence s, boolean primary) {
            TextView t = text(s.toString(), 16, primary ? Color.WHITE : cTitle, true);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(dp(16), 0, dp(16), 0);
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(dp(23));
            g.setColor(primary ? cAccent : (dark ? 0x1FFFFFFF : 0x0F000000));
            t.setBackground(g);
            t.setOnTouchListener((v, e) -> {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.96f).scaleY(0.96f).alpha(0.8f).setDuration(120).start();
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(220).start();
                }
                return false;
            });
            return t;
        }
    }

    /** 对话框背后毛玻璃的模糊半径（dp）。 */
    private static final int DLG_BLUR_DP = 30;
    /** 毛玻璃上叠的白 / 黑底色的不透明度：0x33 = 20%。 */
    private static final int DLG_TINT_ALPHA = 0x33;

    /**
     * 对话框卡片 = 下层页面的模糊副本 + 半透明底色 + 液态玻璃材质（409 / 411，contentType 2，提供边缘高光）。
     * 液态玻璃材质只采样本窗口之下的图层，同一窗口里的页面它模糊不到（实测模糊半径设多大都看得清背后文字），
     * 所以卡片自己把背后那块页面画进来，再用 RenderEffect 模糊。没有硬件加速时退回不透明底色。
     */
    private final class GlassCard extends LinearLayout {
        private final android.graphics.RenderNode node = new android.graphics.RenderNode("dialogBackdrop");
        private final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] pos = new int[2], base = new int[2];
        private boolean tried;
        private android.view.ViewTreeObserver.OnGlobalLayoutListener layoutListener;

        GlassCard(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setWillNotDraw(false);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline o) {
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(DLG_RADIUS));
                }
            });
            setClipToOutline(true);
            float r = dp(DLG_BLUR_DP);
            node.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP));
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (tried) return;
            tried = true;
            // 等首次布局完成（材质按 View 尺寸建立）后再套用
            layoutListener = new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                @Override
                public void onGlobalLayout() {
                    if (getWidth() == 0) return;
                    clearLayoutListener();
                    applyGlass();
                }
            };
            getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
        }

        @Override
        protected void onDetachedFromWindow() {
            clearLayoutListener();
            super.onDetachedFromWindow();
        }

        private void clearLayoutListener() {
            if (layoutListener != null) {
                android.view.ViewTreeObserver vto = getViewTreeObserver();
                if (vto.isAlive()) vto.removeOnGlobalLayoutListener(layoutListener);
                layoutListener = null;
            }
        }

        @Override
        protected void dispatchDraw(Canvas c) {
            boolean blurred = drawBackdrop(c);
            tint.setColor(blurred ? withAlpha(cCard, DLG_TINT_ALPHA) : cCard);
            c.drawRect(0, 0, getWidth(), getHeight(), tint); // 圆角由 outline 裁剪
            super.dispatchDraw(c);
        }

        /** 把卡片背后那块页面画进 RenderNode 并模糊；卡片缩放动画期间按当前缩放换算，保持与背后对齐。 */
        private boolean drawBackdrop(Canvas c) {
            View page = frame;
            if (!c.isHardwareAccelerated() || page == null || !page.isAttachedToWindow()
                    || getWidth() <= 0 || getHeight() <= 0) return false;
            page.getLocationInWindow(base);
            getLocationInWindow(pos);
            float sx = getScaleX() == 0f ? 1f : getScaleX(), sy = getScaleY() == 0f ? 1f : getScaleY();
            node.setPosition(0, 0, getWidth(), getHeight());
            Canvas rc = node.beginRecording();
            try {
                rc.drawColor(cBg); // 页面底色在 DecorView 上，单画页面时要补上
                rc.scale(1f / sx, 1f / sy);
                rc.translate(base[0] - pos[0], base[1] - pos[1]);
                page.draw(rc);
            } finally {
                node.endRecording();
            }
            c.drawRenderNode(node);
            return true;
        }

        private void applyGlass() {
            Object ok = viewCall(this, "setMaterial", dark ? 411 : 409, 2);
            if (Boolean.TRUE.equals(ok)) {
                float r = dp(DLG_RADIUS);
                viewCall(this, "setMaterialCornerRadius", r, r, r, r);
                viewCall(this, "setMaterialAlpha", 1f);
                viewCall(this, "setMaterialFPS", 60, true);
                viewCall(this, "setGlassEffectInnerStrokeLight", -1, dark ? 0.24f : 0.3f, 0.9f, -2f, 1f, 3, 0.64f);
            }
            Log.i(TAG, "dialog glass material " + ok + " (" + (dark ? 411 : 409) + ", ct 2), backdrop blur " + DLG_BLUR_DP + "dp");
        }
    }

    /** 按名称和参数个数反射调用 View 的方法，数字参数按目标类型转换；找不到或失败时返回 null。 */
    private static Object viewCall(View v, String name, Object... args) {
        for (Method m : View.class.getMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
            Class<?>[] ps = m.getParameterTypes();
            Object[] a = new Object[args.length];
            boolean match = true;
            for (int i = 0; i < args.length && match; i++) {
                Object x = args[i];
                if (ps[i] == float.class && x instanceof Number) a[i] = ((Number) x).floatValue();
                else if (ps[i] == int.class && x instanceof Number) a[i] = ((Number) x).intValue();
                else if (ps[i] == boolean.class && x instanceof Boolean) a[i] = x;
                else match = false;
            }
            if (!match) continue;
            try {
                return m.invoke(v, a);
            } catch (Throwable t) {
                Log.w(TAG, "View." + name + ": " + t);
                return null;
            }
        }
        return null;
    }

    private static LinearLayout.LayoutParams margins(int w, int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, -2);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    private static android.widget.EditText findEdit(View v) {
        if (v instanceof android.widget.EditText) return (android.widget.EditText) v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.widget.EditText e = findEdit(g.getChildAt(i));
                if (e != null) return e;
            }
        }
        return null;
    }

    /** OriginUI 输入框：无边框，底部一条细线，强调色光标。 */
    private void styleInput(android.widget.EditText et) {
        et.setTextColor(cTitle);
        et.setHintTextColor(cSummary);
        et.setHighlightColor(withAlpha(cAccent, 0x40));
        et.setPadding(0, dp(10), 0, dp(10));
        GradientDrawable line = new GradientDrawable();
        line.setColor(dark ? 0x33FFFFFF : 0x26000000);
        android.graphics.drawable.LayerDrawable bg = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{line});
        bg.setLayerGravity(0, Gravity.BOTTOM | Gravity.FILL_HORIZONTAL);
        bg.setLayerHeight(0, Math.max(1, dp(1)));
        et.setBackground(bg);
        try {
            GradientDrawable cur = new GradientDrawable();
            cur.setColor(cAccent);
            cur.setSize(dp(2), 0);
            et.setTextCursorDrawable(cur);
        } catch (Throwable ignored) {
        }
    }

    /** 优先用酷安 App 打开主页，没装酷安时用浏览器。 */
    private void openCoolapk() {
        Intent i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("coolmarket://u/" + COOLAPK_UID))
                .setPackage("com.coolapk.market");
        try {
            startActivity(i);
        } catch (Throwable t) {
            openBrowser("https://www.coolapk.com/u/" + COOLAPK_UID);
        }
    }

    /** 用浏览器打开：优先默认浏览器，其次任一已安装浏览器；直接指定包名，不弹「打开方式」、不被其他 App 截走。 */
    private void openBrowser(String url) {
        Intent view = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE);
        String pkg = browserPkg();
        if (pkg != null) view.setPackage(pkg);
        try {
            startActivity(view);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
            } catch (Throwable t2) {
                toast(I18n.t("没有可用的浏览器"));
            }
        }
    }

    private String browserPkg() {
        android.content.pm.PackageManager pm = getPackageManager();
        Intent probe = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com"))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        java.util.List<android.content.pm.ResolveInfo> all = pm.queryIntentActivities(probe, 0);
        java.util.Set<String> browsers = new java.util.HashSet<>();
        for (android.content.pm.ResolveInfo r : pm.queryIntentActivities(
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER), 0)) {
            browsers.add(r.activityInfo.packageName);
        }
        android.content.pm.ResolveInfo def = pm.resolveActivity(probe, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        if (def != null && def.activityInfo != null && browsers.contains(def.activityInfo.packageName)) {
            return def.activityInfo.packageName;
        }
        def = pm.resolveActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER),
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        if (def != null && def.activityInfo != null && browsers.contains(def.activityInfo.packageName)) {
            return def.activityInfo.packageName;
        }
        for (android.content.pm.ResolveInfo r : all) {
            if (browsers.contains(r.activityInfo.packageName)) return r.activityInfo.packageName;
        }
        return null;
    }

    private String curVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 比较 "v3.2" / "3.10" 这类版本号。 */
    static int cmpVer(String a, String b) {
        return Versioning.compare(a, b);
    }

    private static String httpGet(String url, int timeout) throws java.io.IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setConnectTimeout(timeout);
        c.setReadTimeout(timeout);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "FucSuperX");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new java.io.IOException("HTTP " + code);
            try (java.io.InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                return bo.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    /** 所有节点同时请求最新 Release，用最先返回的；返回 {release, 下载节点顺序（最快的在前）}。 */
    private static Object[] fetchLatest() throws Exception {
        String api = "https://api.github.com/repos/" + REPO + "/releases/latest";
        java.util.concurrent.ExecutorService ex = java.util.concurrent.Executors.newFixedThreadPool(MIRRORS.length);
        java.util.concurrent.ExecutorCompletionService<Object[]> cs = new java.util.concurrent.ExecutorCompletionService<>(ex);
        for (String b : MIRRORS) {
            cs.submit(() -> {
                org.json.JSONObject o = new org.json.JSONObject(httpGet(b + api, 8000));
                if (!o.has("tag_name")) throw new java.io.IOException(I18n.t("返回内容无效"));
                return new Object[]{b, o};
            });
        }
        Throwable last = null;
        try {
            for (int i = 0; i < MIRRORS.length; i++) {
                java.util.concurrent.Future<Object[]> f = cs.poll(12, java.util.concurrent.TimeUnit.SECONDS);
                if (f == null) break;
                try {
                    Object[] r = f.get();
                    java.util.List<String> order = new java.util.ArrayList<>();
                    order.add((String) r[0]);
                    for (String b : MIRRORS) if (!b.equals(r[0])) order.add(b);
                    return new Object[]{r[1], order};
                } catch (java.util.concurrent.ExecutionException e) {
                    last = e.getCause();
                }
            }
        } finally {
            ex.shutdownNow();
        }
        throw new java.io.IOException(last == null ? I18n.t("连接超时") : String.valueOf(last.getMessage()));
    }

    /** silent：自动检查，失败和已是最新都不提示。 */
    private void checkUpdate(boolean silent) {
        if (checking) return;
        checking = true;
        if (updVer != null) updVer.setText(I18n.t("检查中…"));
        new Thread(() -> {
            Object[] r = null;
            String err = null;
            try {
                r = fetchLatest();
            } catch (Throwable t) {
                err = t.getMessage();
                Log.w(TAG, "update check: " + t);
            }
            final Object[] res = r;
            final String e = err;
            runOnUiThread(() -> {
                checking = false;
                if (updVer != null) updVer.setText(curVersion());
                if (isFinishing() || isDestroyed()) return;
                if (res == null) {
                    if (!silent) toast(I18n.f("检查更新失败：%s", e));
                } else {
                    @SuppressWarnings("unchecked")
                    java.util.List<String> order = (java.util.List<String>) res[1];
                    onRelease((org.json.JSONObject) res[0], order, silent);
                }
            });
        }, "fsx-update").start();
    }

    private void onRelease(org.json.JSONObject rel, java.util.List<String> bases, boolean silent) {
        String tag = rel.optString("tag_name"), cur = curVersion();
        if (cmpVer(tag, cur) <= 0) {
            if (!silent) toast(I18n.f("已是最新版本 %s", cur));
            return;
        }
        String apk = null;
        long size = -1;
        org.json.JSONArray as = rel.optJSONArray("assets");
        for (int i = 0; as != null && i < as.length(); i++) {
            org.json.JSONObject a = as.optJSONObject(i);
            if (a != null && a.optString("name").endsWith(".apk")) {
                apk = a.optString("browser_download_url");
                size = a.optLong("size", -1);
                break;
            }
        }
        String notes = rel.optString("body", "").trim();
        if (notes.length() > 1200) notes = notes.substring(0, 1200) + "...";
        String page = rel.optString("html_url", "https://github.com/" + REPO + "/releases/latest");
        DialogBuilder b = new DialogBuilder()
                .setTitle(I18n.f("发现新版本 %s", tag))
                .setMessage(I18n.f("当前版本 %s", cur) + (notes.isEmpty() ? "" : "\n\n" + notes))
                .setNegativeButton(I18n.t("取消"), null)
                .setNeutralButton(I18n.t("浏览器打开"), (d, w) -> openBrowser(page));
        if (apk != null && !apk.isEmpty()) {
            final String url = apk;
            final long sz = size;
            b.setPositiveButton(I18n.t("下载并安装"), (d, w) -> download(url, sz, tag, bases));
        }
        b.show();
    }

    private void download(String url, long size, String tag, java.util.List<String> bases) {
        final java.util.concurrent.atomic.AtomicBoolean cancel = new java.util.concurrent.atomic.AtomicBoolean(false);
        GlassDialog dlg = new DialogBuilder()
                .setTitle(I18n.f("下载 %s", tag))
                .setMessage(I18n.t("连接中…"))
                .setCancelable(false)
                .setNegativeButton(I18n.t("取消"), (d, w) -> cancel.set(true))
                .create();
        dlg.show();
        java.io.File f = new java.io.File(getCacheDir(), "update.apk");
        new Thread(() -> {
            String err = I18n.t("没有可用节点");
            for (String b : bases) {
                if (cancel.get()) break;
                String host = b.isEmpty() ? "github.com" : android.net.Uri.parse(b).getHost();
                try {
                    fetchTo(b + url, f, size, host, dlg, cancel);
                    runOnUiThread(() -> {
                        dlg.dismiss();
                        if (!isFinishing() && !isDestroyed()) install(f);
                    });
                    return;
                } catch (Throwable t) {
                    err = I18n.f("%s：%s", host, t.getMessage());
                    Log.w(TAG, "update download via " + host + ": " + t);
                }
            }
            final String e = err;
            runOnUiThread(() -> {
                dlg.dismiss();
                if (!cancel.get() && !isFinishing() && !isDestroyed()) toast(I18n.f("下载失败，%s", e));
            });
        }, "fsx-download").start();
    }

    private void fetchTo(String url, java.io.File f, long size, String host, GlassDialog dlg,
                         java.util.concurrent.atomic.AtomicBoolean cancel)
            throws java.io.IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "FucSuperX");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new java.io.IOException("HTTP " + code);
            long total = c.getContentLengthLong();
            if (total <= 0) total = size;
            long got = 0, lastUi = 0;
            try (java.io.InputStream in = c.getInputStream(); java.io.OutputStream out = new java.io.FileOutputStream(f)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancel.get()) throw new java.io.IOException(I18n.t("已取消"));
                    out.write(buf, 0, n);
                    got += n;
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - lastUi > 150) {
                        lastUi = now;
                        String msg = I18n.f("节点 %s", host) + "\n" + (total > 0 ? (got * 100 / total) + "%" : (got / 1024) + " KB");
                        runOnUiThread(() -> dlg.setMessage(msg));
                    }
                }
            }
        } finally {
            c.disconnect();
        }
        if (size > 0 && f.length() != size) throw new java.io.IOException(I18n.t("文件不完整"));
        android.content.pm.PackageInfo pi = getPackageManager().getPackageArchiveInfo(f.getPath(), 0);
        if (pi == null || !getPackageName().equals(pi.packageName)) throw new java.io.IOException(I18n.t("安装包无效"));
    }

    /** 用系统安装器安装（PackageInstaller 会话，弹出系统确认页）。 */
    private void install(java.io.File f) {
        try {
            android.content.pm.PackageInstaller pi = getPackageManager().getPackageInstaller();
            android.content.pm.PackageInstaller.SessionParams sp = new android.content.pm.PackageInstaller.SessionParams(
                    android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            sp.setAppPackageName(getPackageName());
            sp.setSize(f.length());
            int id = pi.createSession(sp);
            try (android.content.pm.PackageInstaller.Session s = pi.openSession(id)) {
                try (java.io.OutputStream o = s.openWrite("base.apk", 0, f.length());
                     java.io.InputStream in = new java.io.FileInputStream(f)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                    s.fsync(o);
                }
                registerInstallRx();
                Intent cb = new Intent(ACTION_INSTALL).setPackage(getPackageName());
                android.app.PendingIntent pin = android.app.PendingIntent.getBroadcast(this, id, cb,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_MUTABLE);
                s.commit(pin.getIntentSender());
            }
        } catch (Throwable t) {
            Log.w(TAG, "update install: " + t);
            toast(I18n.f("安装失败：%s", t.getMessage()));
        }
    }

    private void registerInstallRx() {
        if (installRx != null) return;
        installRx = new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (isFinishing() || isDestroyed()) return;
                int st = i.getIntExtra(android.content.pm.PackageInstaller.EXTRA_STATUS,
                        android.content.pm.PackageInstaller.STATUS_FAILURE);
                if (st == android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) {
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        try {
                            startActivity(confirm);
                        } catch (Throwable t) {
                            Log.w(TAG, "launch install confirm failed", t);
                            toast(I18n.t("无法打开系统安装确认页"));
                        }
                    }
                } else if (st == android.content.pm.PackageInstaller.STATUS_SUCCESS) {
                    toast(I18n.t("更新完成"));
                } else if (st == android.content.pm.PackageInstaller.STATUS_FAILURE_CONFLICT
                        || st == android.content.pm.PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) {
                    toast(I18n.t("安装失败：签名与当前版本不一致，需先卸载"));
                } else if (st != android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED) {
                    toast(I18n.f("安装失败：%s", i.getStringExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE)));
                }
            }
        };
        android.content.IntentFilter flt = new android.content.IntentFilter(ACTION_INSTALL);
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(installRx, flt, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(installRx, flt);
    }

    void toast(String s) {
        if (WRITE_FAIL.equals(s)) s = I18n.t(WRITE_FAIL);
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private static int indexOf(String[] a, String v) {
        for (int i = 0; i < a.length; i++) if (a[i].equalsIgnoreCase(v)) return i;
        return -1;
    }

    private static int withAlpha(int c, int a) {
        return (c & 0x00FFFFFF) | (a << 24);
    }

    private static int blend(int a, int b, float t) {
        int aa = Color.alpha(a), ar = Color.red(a), ag = Color.green(a), ab = Color.blue(a);
        int ba = Color.alpha(b), br = Color.red(b), bg = Color.green(b), bb = Color.blue(b);
        return Color.argb(Math.round(aa + (ba - aa) * t), Math.round(ar + (br - ar) * t),
                Math.round(ag + (bg - ag) * t), Math.round(ab + (bb - ab) * t));
    }

    /**
     * 配置读写：只走 LSPosed 远程偏好（框架同步给作用域进程，键名去掉 persist.land.）。
     * 可分享的键在对应分组使用参数包时读写参数包（pk_），见 Pack。
     * 未连接 LSPosed 服务时读到默认值、写入失败，页面显示激活指引。
     */
    static final class Prop {
        private static final String PREFIX = "persist.land.";
        private static volatile android.content.SharedPreferences prefs;
        private static volatile io.github.libxposed.service.XposedService service;
        private static final java.util.Set<Runnable> listeners = new java.util.LinkedHashSet<>();
        private static boolean listening;

        static synchronized void addListener(Runnable cb) {
            if (cb != null) listeners.add(cb);
            if (listening) {
                if (prefs != null && cb != null) cb.run();
                return;
            }
            listening = true;
            io.github.libxposed.service.XposedServiceHelper.registerListener(
                    new io.github.libxposed.service.XposedServiceHelper.OnServiceListener() {
                        @Override
                        public void onServiceBind(io.github.libxposed.service.XposedService s) {
                            service = s;
                            try {
                                prefs = s.getRemotePreferences("config");
                                Log.i(TAG, "remote prefs bound, framework=" + s.getFrameworkName() + " api=" + s.getApiVersion());
                            } catch (Throwable t) {
                                Log.w(TAG, "remote prefs: " + t);
                            }
                            java.util.List<Runnable> copy;
                            synchronized (Prop.class) {
                                copy = new java.util.ArrayList<>(listeners);
                            }
                            for (Runnable r : copy) r.run();
                        }

                        @Override
                        public void onServiceDied(io.github.libxposed.service.XposedService s) {
                            prefs = null;
                            service = null;
                        }
                    });
        }

        static synchronized void removeListener(Runnable cb) {
            if (cb != null) listeners.remove(cb);
        }

        static boolean remote() {
            return prefs != null;
        }

        static io.github.libxposed.service.XposedService service() {
            return service;
        }

        /** 该分组是否正在使用参数包。 */
        static boolean using(String sec) {
            return "1".equals(raw(PREFIX + "copy_" + sec, "0").trim());
        }

        /** 写入目标：分组正在使用参数包时写进参数包（pk_），否则写用户自己的设置。 */
        private static String target(String key) {
            String k = rk(key), sec = Pack.section(k);
            return sec != null && using(sec) ? Pack.PK + k : k;
        }

        static boolean setUsing(String sec) {
            return edit(e -> e.putString("copy_" + sec, "1"));
        }

        /** 替换参数包：清掉旧的 pk_*，写入新值，并打开 enable 里各分组的使用开关。 */
        static boolean writePack(java.util.Map<String, String> vals, java.util.List<String> enable) {
            return edit(e -> {
                for (String[][] sec : Pack.KEYS)
                    for (String[] kd : sec)
                        if (!kd[0].isEmpty()) e.remove(Pack.PK + kd[0]);
                for (java.util.Map.Entry<String, String> x : vals.entrySet()) {
                    if (Pack.section(x.getKey()) != null && Pack.validValue(x.getKey(), x.getValue()))
                        e.putString(Pack.PK + x.getKey(), x.getValue());
                }
                for (String s : enable) e.putString("copy_" + s, "1");
            });
        }

        /** 停止使用某分组的参数包；base 不为空时用它覆盖该分组自己的设置（默认参数包）。 */
        static boolean stopUsing(String sec, java.util.Map<String, String> base) {
            return edit(e -> {
                restore(e, sec, base);
                e.putString("copy_" + sec, "0");
            });
        }

        /** 清除参数包：正在使用的分组先按 base 覆盖自己的设置，再关闭开关、删掉参数包。 */
        static boolean clearPack(java.util.Map<String, String> base) {
            return edit(e -> {
                for (String s : Pack.SECTIONS) {
                    if (using(s)) restore(e, s, base);
                    e.putString("copy_" + s, "0");
                }
                for (String[][] sec : Pack.KEYS)
                    for (String[] kd : sec)
                        if (!kd[0].isEmpty()) e.remove(Pack.PK + kd[0]);
                e.remove("pack_from");
            });
        }

        private static void restore(android.content.SharedPreferences.Editor e, String sec,
                                    java.util.Map<String, String> base) {
            if (base == null) return;
            for (int i = 0; i < Pack.SECTIONS.length; i++) {
                if (!Pack.SECTIONS[i].equals(sec)) continue;
                for (String[] kd : Pack.KEYS[i]) {
                    if (kd[0].isEmpty()) continue;
                    String v = base.get(kd[0]);
                    if (Pack.validValue(kd[0], v)) e.putString(kd[0], v);
                }
            }
        }

        /** 一次提交多项修改。同步提交，页面随后重建能读到新值；不支持 commit 时退回 apply。 */
        private static boolean edit(java.util.function.Consumer<android.content.SharedPreferences.Editor> fn) {
            android.content.SharedPreferences p = prefs;
            if (p == null) return false;
            try {
                android.content.SharedPreferences.Editor e = p.edit();
                fn.accept(e);
                try {
                    return e.commit();
                } catch (UnsupportedOperationException u) {
                    e.apply();
                    return true;
                }
            } catch (Throwable t) {
                Log.w(TAG, "prefs edit: " + t);
                return false;
            }
        }

        private static String rk(String key) {
            return key.startsWith(PREFIX) ? key.substring(PREFIX.length()) : key;
        }

        /** 当前生效的值：分组正在使用参数包且包里有这个键时取参数包的值（与作用域进程 Conf.get 一致）。 */
        static String get(String key, String def) {
            String k = rk(key), sec = Pack.section(k);
            if (sec != null && using(sec)) {
                String packed = PREFIX + Pack.PK + k;
                if (has(packed)) {
                    String v = raw(packed, "");
                    if (!v.isEmpty() || Pack.allowsEmpty(k)) return v;
                }
            }
            return raw(key, def);
        }

        static boolean has(String key) {
            android.content.SharedPreferences p = prefs;
            if (p == null) return false;
            try {
                return p.contains(rk(key));
            } catch (Throwable ignored) {
                return false;
            }
        }

        static String raw(String key, String def) {
            android.content.SharedPreferences p = prefs;
            if (p != null) {
                try {
                    String v = p.getString(rk(key), null);
                    if (v != null && !v.isEmpty()) return v;
                } catch (Throwable ignored) {
                }
            }
            return def;
        }

        static boolean set(String key, String value) {
            if (key == null || value == null || !key.matches("persist\\.land\\.[a-z_]+")) return false;
            if (Pack.section(rk(key)) != null) {
                if (!Pack.validValue(rk(key), value)) return false;
            } else if (!value.matches("[A-Za-z0-9._-]{1,32}") && !value.matches("#[0-9A-Fa-f]{6}")) {
                return false;
            }
            android.content.SharedPreferences p = prefs;
            if (p != null) {
                try {
                    p.edit().putString(target(key), value).apply(); // 使用参数包时修改保存进参数包
                    return true;
                } catch (Throwable t) {
                    Log.w(TAG, "prefs write: " + t);
                }
            }
            return false;
        }

        /** 写入长字符串或列表值（如逗号分隔的白名单包名列表，可为空串），同步提交便于返回上一页立即读取。 */
        static boolean setRaw(String key, String value) {
            if (key == null || value == null || !key.matches("persist\\.land\\.[a-z_]+")) return false;
            String k = rk(key);
            if (Pack.section(k) != null && !Pack.validValue(k, value)) return false;
            return edit(e -> e.putString(target(key), value));
        }
    }
}
