package io.github.luze0y.fucsuperx;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import dalvik.system.BaseDexClassLoader;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam;

/**
 * FucSuperX Xposed 通用入口：严格按进程隔离分发各功能模块，绝不引用任何 UI / 图形类以保证 system_server 干净。
 *
 * 进程分发：
 * - system_server：仅初始化远程偏好与实况通知白名单；
 * - com.android.systemui：面板模糊帧率、系统液态玻璃、通知中心增强、状态栏胶囊、双卡信号堆叠，
 *   并监听 SystemUIPlugin 动态加载以挂载插件背景模糊、白名单、普通通知上岛发送端与通知中心头部；
 * - com.vivo.systemuiplugin（主进程）：系统液态玻璃（含插件 APK 背景模糊）、白名单设置入口；
 * - com.vivo.systemuiplugin:island：原子岛液态玻璃（IslandGlass）、胶囊左伸（IslandLeftShift）、
 *   普通通知上岛渲染端（IslandNoticeRenderer）与实况白名单；
 * - com.bbk.launcher2 主进程：多任务（LauncherRecents）、桌面 Dock（LauncherDock）、小组件（LauncherWidget）与负一屏过渡模糊（HiboardGlass）；
 * - com.vivo.hiboard / com.vivo.connbase.connectcenter 主进程：应用液态玻璃（SystemGlass）与负一屏模糊层；
 * - 系统升级 / 系统设置：对应独立 Hook。
 */
public class ModuleEntry extends XposedModule {
    private static final String TAG = "FucSuperX";
    private static final String SYSUI = "com.android.systemui";
    private static final String PLUGIN_APK = "SystemUIPlugin";
    private static final String PLUGIN_PKG = "com.vivo.systemuiplugin";
    private static final String LAUNCHER = LauncherDock.PKG;

    private String processName = "";
    private volatile boolean systemServer;
    private volatile boolean dexLoaderHooked;
    private volatile boolean islandInstalled;
    private volatile ClassLoader systemUiLoader;

    private final Set<ClassLoader> hookedLoaders = Collections.newSetFromMap(new WeakHashMap<>());
    private SystemGlass systemGlass;
    private IslandGlass islandGlass;
    private IslandLeftShift islandLeftShift;

    static {
        Log.i(TAG, "module class loaded");
    }

    public ModuleEntry() {
        Log.i(TAG, "module constructed");
    }

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
        systemServer = param.isSystemServer()
                || "system".equals(processName)
                || "android".equals(processName)
                || "system_server".equals(processName);
        Log.i(TAG, "onModuleLoaded process=" + processName + " sys=" + systemServer + " api=" + safeApi());
        Conf.init(this, processName);
        IslandWhitelist.init();
        if (systemServer) return; // system_server 严格隔离：绝不初始化任何非白名单模块
        if (SYSUI.equals(processName) || isIslandProcess()) {
            Conf.subscribe(k -> {
                if ("ui_lang".equals(k)) I18n.setOverride(Conf.get(I18n.PROP_LANG, I18n.LANG_AUTO));
            });
            I18n.setOverride(Conf.get(I18n.PROP_LANG, I18n.LANG_AUTO));
        }
        IslandNoticeConfig.init();
        if (SystemGlass.wants(processName)) {
            try {
                boolean appGlassHost = "com.vivo.hiboard".equals(processName)
                        || "com.vivo.connbase.connectcenter".equals(processName);
                (systemGlass = new SystemGlass(this, appGlassHost)).install();
            } catch (Throwable t) {
                error("system glass install failed", t);
            }
        }
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        systemServer = true;
        Log.i(TAG, "onSystemServerStarting process=" + processName);
        Conf.init(this, processName);
        IslandWhitelist.init();
        try {
            IslandWhitelist.installSystemServer(this, param.getClassLoader());
        } catch (Throwable t) {
            error("island whitelist system_server install failed", t);
        }
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        if (systemServer || !param.isFirstPackage()) return;
        String pkg = param.getPackageName();
        if (SYSUI.equals(pkg) && SYSUI.equals(processName)) {
            systemUiLoader = param.getDefaultClassLoader();
            installPluginDexHook();
        } else if (PLUGIN_PKG.equals(pkg) && isIslandProcess()) {
            ensureIslandInstalled();
        }
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (systemServer) return;
        String pkg = param.getPackageName();
        if (PLUGIN_PKG.equals(pkg) && param.isFirstPackage()) {
            ClassLoader pluginCl = param.getClassLoader();
            onPluginLoader(pluginCl);
            if (PLUGIN_PKG.equals(processName)) {
                if (systemGlass != null) {
                    try {
                        systemGlass.installPluginBg(pluginCl, param.getApplicationInfo());
                    } catch (Throwable t) {
                        error("system glass plugin bg install failed", t);
                    }
                }
                try {
                    IslandWhitelist.installSettings(this, pluginCl);
                } catch (Throwable t) {
                    error("island whitelist settings install failed", t);
                }
            }
        }
        if (SYSUI.equals(pkg) && SYSUI.equals(processName) && param.isFirstPackage()) {
            ClassLoader cl = param.getClassLoader();
            systemUiLoader = cl;
            installPluginDexHook(); // Retry if every constructor registration failed earlier.
            // Retry notification preflight for classes already visible to the ready loader.
            // Keep unrelated view-module installation on its existing route.
            try {
                IslandWhitelist.installPlugin(this, cl);
            } catch (Throwable t) {
                error("island notification ready-loader install failed", t);
            }
            try {
                PanelBlurFps.install(this, cl);
            } catch (Throwable t) {
                error("panel blur fps install failed", t);
            }
            if (systemGlass != null) {
                try {
                    systemGlass.installSysui(cl, param.getApplicationInfo());
                } catch (Throwable t) {
                    error("system glass bg blur install failed", t);
                }
            }
            try {
                new NcLand(this).install(cl);
            } catch (Throwable t) {
                error("nc land install failed", t);
            }
            try {
                new NcTopBlur(this).install(cl);
            } catch (Throwable t) {
                error("nc top blur install failed", t);
            }
            try {
                new NcSpacing(this).install(cl);
            } catch (Throwable t) {
                error("nc spacing install failed", t);
            }
            try {
                new NcBackground(this).install(cl);
            } catch (Throwable t) {
                error("nc background install failed", t);
            }
            try {
                new SbCapsule(this).install(cl);
            } catch (Throwable t) {
                error("sb capsule install failed", t);
            }
            try {
                new SbSignalStack(this).install(cl);
            } catch (Throwable t) {
                error("sb signal stack install failed", t);
            }
        }
        if (UpdaterHook.PKG.equals(pkg) && param.isFirstPackage()) {
            try {
                new UpdaterHook(this).install(param.getClassLoader(), param.getApplicationInfo(), processName);
            } catch (Throwable t) {
                error("updater hook install failed", t);
            }
        }
        if (LAUNCHER.equals(pkg) && LAUNCHER.equals(processName) && param.isFirstPackage()) {
            try {
                new LauncherRecents(this).install(param.getClassLoader(), param.getApplicationInfo());
            } catch (Throwable t) {
                error("launcher recents install failed", t);
            }
            try {
                new LauncherDock(this).install(param.getClassLoader(), param.getApplicationInfo());
            } catch (Throwable t) {
                error("launcher dock install failed", t);
            }
            try {
                new LauncherWidget(this).install(param.getClassLoader(), param.getApplicationInfo());
            } catch (Throwable t) {
                error("launcher widget install failed", t);
            }
            try {
                HiboardGlass.installLauncher(this, param.getClassLoader(), param.getApplicationInfo());
            } catch (Throwable t) {
                error("hiboard scene glass install failed", t);
            }
        }
        if ("com.vivo.hiboard".equals(pkg) && "com.vivo.hiboard".equals(processName)
                && param.isFirstPackage()) {
            try {
                HiboardGlass.installHiboard(this);
            } catch (Throwable t) {
                error("hiboard surface glass install failed", t);
            }
        }
        if (SettingsHook.PKG.equals(pkg) && param.isFirstPackage()) {
            try {
                new SettingsHook(this).install(param.getClassLoader(), param.getApplicationInfo());
            } catch (Throwable t) {
                error("settings entry install failed", t);
            }
        }
    }

    /** 仅在 SystemUI 主进程监听 SystemUIPlugin 的 BaseDexClassLoader 创建。 */
    private synchronized void installPluginDexHook() {
        if (dexLoaderHooked) return;
        int n = 0;
        for (Constructor<?> k : BaseDexClassLoader.class.getDeclaredConstructors()) {
            Class<?>[] ps = k.getParameterTypes();
            if (ps.length == 0 || ps[0] != String.class) continue;
            try {
                hook(k).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                    Object r = chain.proceed();
                    Object dex = chain.getArg(0);
                    if (dex instanceof String && isPluginDex((String) dex)) {
                        info("plugin loader created: " + dex);
                        onPluginLoader((ClassLoader) chain.getThisObject());
                    }
                    return r;
                });
                n++;
            } catch (Throwable t) {
                warn("hook " + k + " failed", t);
            }
        }
        dexLoaderHooked = n > 0;
        info("BaseDexClassLoader ctor hooks: " + n + " in " + processName);
    }

    /** 仅在 :island 进程创建并安装 IslandGlass（View 层 Hook）与 IslandLeftShift。 */
    private synchronized void ensureIslandInstalled() {
        if (islandInstalled || !isIslandProcess()) return;
        islandInstalled = true;
        try {
            IslandGlass glass = new IslandGlass(this);
            glass.install();
            islandGlass = glass;
        } catch (Throwable t) {
            error("island glass view install failed", t);
        }
        try {
            islandLeftShift = new IslandLeftShift(this);
        } catch (Throwable t) {
            error("island left-shift init failed", t);
        }
    }

    private synchronized void onPluginLoader(ClassLoader cl) {
        if (cl == null) return;
        // Notification installers own their idempotency and retry failed preflights.
        // Do not let the unrelated view-module loader gate suppress those retries.
        try {
            IslandWhitelist.installPlugin(this, cl);
        } catch (Throwable t) {
            error("island whitelist plugin install failed", t);
        }
        if (SYSUI.equals(processName)) {
            try {
                IslandNoticePoster.install(this, cl);
            } catch (Throwable t) {
                error("island notice poster install failed", t);
            }
        } else if (isIslandProcess()) {
            try {
                IslandNoticeRenderer.install(this, cl);
            } catch (Throwable t) {
                error("island notice renderer install failed", t);
            }
        }
        if (!hookedLoaders.add(cl)) return;
        if (SYSUI.equals(processName)) {
            if (systemGlass != null) {
                try {
                    systemGlass.installPluginBg(cl, null);
                } catch (Throwable t) {
                    error("system glass plugin bg install failed", t);
                }
            }
            try {
                new NcHeader(this, systemUiLoader).install(cl);
            } catch (Throwable t) {
                error("nc header install failed", t);
            }
        } else if (isIslandProcess()) {
            ensureIslandInstalled();
            if (islandGlass != null) {
                try {
                    islandGlass.onPluginLoader(cl);
                } catch (Throwable t) {
                    error("island glass plugin install failed", t);
                }
            }
            if (islandLeftShift != null) {
                try {
                    islandLeftShift.onPluginLoader(cl);
                } catch (Throwable t) {
                    error("island left-shift plugin install failed", t);
                }
            }
        }
    }

    private boolean isIslandProcess() {
        return processName != null && processName.endsWith(":island");
    }

    /** 内置版在 /system/priv-app/SystemUIPlugin/，更新版在 /data/app/…/com.vivo.systemuiplugin-…/。 */
    private static boolean isPluginDex(String dex) {
        return dex.contains(PLUGIN_APK) || dex.contains(PLUGIN_PKG + "-") || dex.contains("/" + PLUGIN_PKG + "/");
    }

    private String safeApi() {
        try { return String.valueOf(getApiVersion()); } catch (Throwable t) { return "?" + t; }
    }

    private void info(String s) {
        Log.i(TAG, s);
        try { log(Log.INFO, TAG, s); } catch (Throwable ignored) { }
    }

    private void warn(String s, Throwable t) {
        Log.w(TAG, s, t);
        try { log(Log.WARN, TAG, s, t); } catch (Throwable ignored) { }
    }

    private void error(String s, Throwable t) {
        Log.e(TAG, s, t);
        try { log(Log.ERROR, TAG, s, t); } catch (Throwable ignored) { }
    }
}
