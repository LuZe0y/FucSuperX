package io.github.luze0y.fucsuperx;

import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * 开放 OriginOS 7 原子岛 Android 16 实况通知（Live Updates / Promoted Ongoing）白名单。
 *
 * 严禁在此类 import 或引用任何 android.view / android.widget / android.graphics 类，
 * 以确保在 system_server（android 进程）加载绝对安全。
 *
 * Hook 判定路径（shouldAllow）仅做单次 volatile 不可变快照读取与哈希集合查询：
 * 绝不做 IO、绝不拿锁、绝不阻塞 NotificationManagerService 锁路径。
 */
final class IslandWhitelist {
    private static final String TAG = "FucSuperX";

    static final String PROP_ON = "persist.land.island_wl_on";
    static final String PROP_MODE = "persist.land.island_wl_mode";
    static final String PROP_PKGS = "persist.land.island_wl_pkgs";
    static final String PERM_PROMOTED = "android.permission.POST_PROMOTED_NOTIFICATIONS";

    static final String MODE_ALL = "all";
    static final String MODE_CUSTOM = "custom";

    private static final String CLS_NMS_IMPL = "com.android.server.notification.VivoNotificationManagerServiceImpl";
    private static final String MTD_NMS_IMPL = "isInLiveupdateWhiteList";

    private static final String CLS_PLUGIN_HELPER = "com.vivo.systemuiplugin.common.whitelist.LiveUpdateWhitelistHelper";
    private static final String MTD_PLUGIN_HELPER = "isInWhitelist";
    // 17.0.9.51 DEX: Helper only owns sCache; this policy now performs Set.contains.
    private static final String CLS_PLUGIN_POLICY = "com.vivo.systemuiplugin.notification.superx.policy.VivoSuperXNotificationPolicy";
    private static final String MTD_PLUGIN_POLICY = "isInLiveUpdateWhitelist";

    private static final String CLS_SETTING_UTILS = "com.vivo.systemui.statusbar.notification.settings.utils.VIvoNotificationSettingUtils";
    private static final String MTD_SETTING_UTILS = "isInLiveUpdateWhitelist";

    private static final Set<String> IGNORED_SYSTEM_PKGS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "com.google.android.setupwizard",
            "android",
            "com.android.incallui",
            "com.android.egg"
    )));

    private static final class Snapshot {
        static final Snapshot DISABLED = new Snapshot(false, false, false, Collections.emptySet());

        final boolean on;
        final boolean allowAll;
        final boolean custom;
        final Set<String> pkgs;

        Snapshot(boolean on, boolean allowAll, boolean custom, Set<String> pkgs) {
            this.on = on;
            this.allowAll = allowAll;
            this.custom = custom;
            this.pkgs = pkgs;
        }
    }

    private static volatile Snapshot snapshot = Snapshot.DISABLED;
    private static final AtomicBoolean SUBSCRIBED = new AtomicBoolean(false);

    private static final Set<Method> HOOKED_SYSTEM_SERVER = new HashSet<>();
    private static final Set<Method> HOOKED_PLUGIN = new HashSet<>();
    private static final Set<Method> HOOKED_CONVERSION = new HashSet<>();
    private static final Set<Method> HOOKED_SETTINGS = new HashSet<>();

    private IslandWhitelist() {
    }

    /** 初始化内存配置快照并订阅远程偏好变更（幂等，可安全重复调用）。 */
    static void init() {
        reload();
        if (SUBSCRIBED.compareAndSet(false, true)) {
            Conf.subscribe(k -> {
                if (k != null && k.startsWith("island_wl_")) {
                    reload();
                    Snapshot s = snapshot;
                    Log.i(TAG, "[IslandWhitelist] config updated: key=" + k
                            + " on=" + s.on
                            + " mode=" + (s.allowAll ? MODE_ALL : (s.custom ? MODE_CUSTOM : "invalid"))
                            + " pkgs=" + s.pkgs.size());
                }
            });
        }
    }

    /** 从 Conf 重新构建不可变内存快照并原子替换。 */
    static void reload() {
        try {
            updateSnapshot(
                    Conf.get(PROP_ON, "0"),
                    Conf.get(PROP_MODE, MODE_ALL),
                    Conf.get(PROP_PKGS, "")
            );
        } catch (Throwable t) {
            Log.w(TAG, "[IslandWhitelist] reload failed, keeping previous snapshot", t);
        }
    }

    /** 根据原始配置字符串刷新内存快照（无 Android 依赖，便于单测）。 */
    static void updateSnapshot(String onRaw, String modeRaw, String pkgsRaw) {
        String onTrim = onRaw == null ? "" : onRaw.trim();
        boolean on = "1".equals(onTrim) || "true".equalsIgnoreCase(onTrim);
        if (!on) {
            snapshot = Snapshot.DISABLED;
            return;
        }
        String modeTrim = modeRaw == null ? "" : modeRaw.trim();
        boolean allowAll = modeTrim.isEmpty() || MODE_ALL.equalsIgnoreCase(modeTrim);
        boolean custom = !allowAll && MODE_CUSTOM.equalsIgnoreCase(modeTrim);
        Set<String> pkgs = custom ? parsePkgs(pkgsRaw) : Collections.emptySet();
        snapshot = new Snapshot(true, allowAll, custom, pkgs);
    }

    static Set<String> parsePkgs(String raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptySet();
        Set<String> set = new HashSet<>();
        int start = 0;
        int len = raw.length();
        while (start <= len) {
            int comma = raw.indexOf(',', start);
            int end = comma < 0 ? len : comma;
            if (end > start) {
                String pkg = raw.substring(start, end).trim();
                if (!isIgnoredSystemPkg(pkg)) {
                    set.add(pkg);
                }
            }
            if (comma < 0) break;
            start = comma + 1;
        }
        return set.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(set);
    }

    /** 对 null / 空串及系统黑名单包返回 true。 */
    static boolean isIgnoredSystemPkg(String pkg) {
        if (pkg == null) return true;
        String trimmed = pkg.trim();
        return trimmed.isEmpty() || IGNORED_SYSTEM_PKGS.contains(trimmed);
    }

    /**
     * Hook 热路径判定：单次 volatile 读取，无 IO、无锁。
     * 未命中返回 false，由调用处放行原方法，绝不破坏系统原有白名单。
     */
    static boolean shouldAllow(String pkg) {
        Snapshot s = snapshot;
        if (!s.on || isIgnoredSystemPkg(pkg)) return false;
        if (s.allowAll) return true;
        return s.custom && s.pkgs.contains(pkg);
    }

    /** Hook 1：system_server 进程，放行 VivoNotificationManagerServiceImpl.isInLiveupdateWhiteList(String)。 */
    static void installSystemServer(XposedModule module, ClassLoader cl) {
        hookWhitelistMethod(module, cl, HOOKED_SYSTEM_SERVER, "system_server", CLS_NMS_IMPL, MTD_NMS_IMPL);
    }

    /** Hook 2：com.android.systemui 插件 ClassLoader 及 com.vivo.systemuiplugin（含 :island）。 */
    static void installPlugin(XposedModule module, ClassLoader cl) {
        hookLiveUpdateConversion(module, cl);
        if (!hookWhitelistMethod(module, cl, HOOKED_PLUGIN, "plugin", CLS_PLUGIN_HELPER, MTD_PLUGIN_HELPER)) {
            hookWhitelistMethod(module, cl, HOOKED_PLUGIN, "plugin-policy", CLS_PLUGIN_POLICY, MTD_PLUGIN_POLICY);
        }
    }

    /** Hook 3：com.vivo.systemuiplugin 主进程，解锁系统「应用通知管理 → 显示实时活动」开关。 */
    static void installSettings(XposedModule module, ClassLoader cl) {
        hookWhitelistMethod(module, cl, HOOKED_SETTINGS, "settings", CLS_SETTING_UTILS, MTD_SETTING_UTILS);
    }

    /** 17.0.9.51 domestic conversion reads sCache directly, bypassing policy hooks.
     * Run the original exactly once. Only supplement a false domestic result;
     * never replace Set.contains, mutate sCache, or override overseas fallbacks.
     * Resolve the exact signature and all gates before registering (fail closed).
     */
    private static void hookLiveUpdateConversion(XposedModule module, ClassLoader cl) {
        hookLiveUpdateRecognition(module, cl,
                "com.vivo.notification.template.v2.SuperXUtils", "shouldLiveUpdateConvertToIsland");
        hookLiveUpdateRecognition(module, cl,
                "com.vivo.notification.template.v2.SuperXTemplateUtils", "isLiveNotification");
    }

    // APK 17.0.9.51: both domestic branches use the same three gates before sCache.
    // Share only the additive user policy; retain each original result and overseas fallback.
    private static void hookLiveUpdateRecognition(XposedModule module, ClassLoader cl,
                                                  String className, String methodName) {
        if (module == null || cl == null) return;
        try {
            Class<?> sbn = Class.forName("android.service.notification.StatusBarNotification", false, cl);
            Class<?> notification = Class.forName("android.app.Notification", false, cl);
            Class<?> utils = Class.forName(className, false, cl);
            Class<?> template = Class.forName("com.vivo.notification.template.v2.SuperXTemplateUtils", false, cl);
            Class<?> build = Class.forName("android.os.FtBuild", false, cl);
            Method convert = findMethod(utils, methodName, sbn);
            Method overseas = findMethod(build, "isOverSeas");
            Method custom = findMethod(template, "isPromotedCustomStyle", sbn);
            Method promotable = findMethod(notification, "hasPromotableCharacteristics");
            Method ongoing = findMethod(notification, "isPromotedOngoing");
            Method getNotification = findMethod(sbn, "getNotification");
            Method getPackage = findMethod(sbn, "getPackageName");
            for (Method gate : new Method[]{convert, overseas, custom, promotable, ongoing}) {
                if (gate == null || (gate.getReturnType() != boolean.class
                        && gate.getReturnType() != Boolean.class)) return;
            }
            if (!Modifier.isStatic(convert.getModifiers()) || !Modifier.isStatic(overseas.getModifiers())
                    || !Modifier.isStatic(custom.getModifiers()) || getNotification == null
                    || getNotification.getReturnType() != notification || getPackage == null
                    || getPackage.getReturnType() != String.class) return;
            synchronized (HOOKED_CONVERSION) {
                if (HOOKED_CONVERSION.contains(convert)) return;
                module.hook(convert).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    // Keep original exceptions and non-false results, including boxed null, untouched.
                    Object original = chain.proceed();
                    if (!Boolean.FALSE.equals(original)) return original;
                    try {
                        Object item = chain.getArg(0);
                        if (!sbn.isInstance(item)) return original;
                        String pkg = (String) getPackage.invoke(item);
                        if (!shouldAllow(pkg) || !Boolean.FALSE.equals(overseas.invoke(null))) return original;
                        Object n = getNotification.invoke(item);
                        if (notification.isInstance(n)
                                && Boolean.TRUE.equals(promotable.invoke(n))
                                && Boolean.TRUE.equals(custom.invoke(null, item))
                                && Boolean.TRUE.equals(ongoing.invoke(n))) return Boolean.TRUE;
                    } catch (Throwable ignored) {
                        // Unknown ROM API or failing gate: retain the observed original result.
                    }
                    return original;
                });
                HOOKED_CONVERSION.add(convert);
            }
            info(module, "[IslandWhitelist] hook installed [plugin-live-recognition]: " + convert);
        } catch (Throwable t) {
            warn(module, "[IslandWhitelist] live recognition hook unavailable: " + methodName, t);
        }
    }

    private static boolean hookWhitelistMethod(
            XposedModule module,
            ClassLoader cl,
            Set<Method> hookedSet,
            String role,
            String className,
            String methodName) {
        if (module == null || cl == null) return false;
        try {
            Class<?> cls = Class.forName(className, false, cl);
            Method m = findMethod(cls, methodName, String.class);
            if (m == null) {
                warn(module, "[IslandWhitelist] method not found [" + role + "]: " + className + "." + methodName, null);
                return false;
            }
            Class<?> ret = m.getReturnType();
            if (ret != boolean.class && ret != Boolean.class) {
                warn(module, "[IslandWhitelist] unexpected return type [" + role + "]: " + m, null);
                return false;
            }
            // Commit only after successful registration; deduplicate delegated loaders by Method.
            synchronized (hookedSet) {
                if (hookedSet.contains(m)) return true;
                module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    try {
                        Object a0 = chain.getArg(0);
                        if (a0 instanceof String && shouldAllow((String) a0)) {
                            return Boolean.TRUE;
                        }
                    } catch (Throwable t) {
                        // 兜底：异常时绝不影响原方法正常执行
                    }
                    return chain.proceed();
                });
                hookedSet.add(m);
            }
            info(module, "[IslandWhitelist] hook installed [" + role + "]: " + className + "." + methodName);
            return true;
        } catch (Throwable t) {
            warn(module, "[IslandWhitelist] hook failed [" + role + "]: " + className + "." + methodName, t);
            return false;
        }
    }

    private static Method findMethod(Class<?> c, String name, Class<?>... types) {
        for (; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static void info(XposedModule module, String msg) {
        Log.i(TAG, msg);
        try {
            module.log(Log.INFO, TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    private static void warn(XposedModule module, String msg, Throwable t) {
        Log.w(TAG, msg, t);
        try {
            if (t == null) module.log(Log.WARN, TAG, msg);
            else module.log(Log.WARN, TAG, msg, t);
        } catch (Throwable ignored) {
        }
    }
}
