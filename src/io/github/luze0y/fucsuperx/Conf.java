package io.github.luze0y.fucsuperx;

import android.content.SharedPreferences;
import android.util.Log;

import io.github.libxposed.api.XposedInterface;

/**
 * 作用域进程（SystemUI / 原子岛插件 / 设置）里的配置读取。
 *
 * 只读 LSPosed 远程偏好（模块界面写入，框架同步到各作用域进程），键名 = persist.land.* 去掉前缀；
 * 未设置或远程偏好不可用时用默认值。
 *
 * 「抄作业」：copy_<分组>=1 时，该分组可分享的键（见 Pack）优先取参数包里的 pk_<键>，包里没有再取用户自己的值。
 * 同一分组 120ms 内的多次变化（导入参数包、恢复默认参数包等一次改很多键）节流：首个立即通知，
 * 其余合并后通知该分组涉及的全部配置域，确保桌面、小组件、通知背景等订阅者都能重读。
 */
final class Conf {
    static final String GROUP = "config";
    private static final String TAG = "FucSuperX";
    private static final String PREFIX = "persist.land.";

    private static volatile SharedPreferences prefs;
    @SuppressWarnings("FieldCanBeLocal")
    private static SharedPreferences.OnSharedPreferenceChangeListener keep; // 监听器是弱引用，需要强持有

    private Conf() {
    }

    static void init(XposedInterface x, String process) {
        if (prefs != null) return;
        SharedPreferences p;
        try {
            p = x.getRemotePreferences(GROUP);
        } catch (Throwable t) {
            Log.w(TAG, "remote prefs unavailable in " + process + ": " + t);
            return;
        }
        prefs = p;
        if (p == null) return;
        keep = (sp, k) -> {
            if (k == null || k.startsWith("pack_")) return;
            String key = k, sec;
            if (k.startsWith("copy_")) {
                sec = k.substring(5);
                if (Pack.triggers(sec).isEmpty()) return;
                key = null; // A group switch must notify every subscriber in the group.
            } else {
                if (k.startsWith(Pack.PK)) key = k.substring(Pack.PK.length());
                sec = Pack.section(key);
                if (sec == null) {
                    if (!k.startsWith(Pack.PK)) dispatch(k);
                    return;
                }
            }
            throttle(sec, key);
        };
        try {
            p.registerOnSharedPreferenceChangeListener(keep);
        } catch (Throwable t) {
            Log.w(TAG, "prefs listener: " + t);
        }
    }

    private static void dispatch(String k) {
        for (java.util.function.Consumer<String> c : SUBS) {
            try {
                c.accept(k);
            } catch (Throwable t) {
                Log.w(TAG, "conf subscriber: " + t);
            }
        }
    }

    private static void dispatchSection(String sec) {
        for (String key : Pack.triggers(sec)) dispatch(key);
    }

    private static final long WINDOW = 120;
    private static final java.util.Map<String, Long> LAST = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Set<String> PENDING = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile android.os.Handler main;

    /** 按分组节流：窗口外立即通知；窗口内合并后在主线程通知分组涉及的全部配置域。 */
    private static void throttle(String sec, String key) {
        long now = android.os.SystemClock.uptimeMillis();
        Long last = LAST.get(sec);
        if (last == null || now - last >= WINDOW) {
            LAST.put(sec, now);
            if (key == null) dispatchSection(sec);
            else dispatch(key);
            return;
        }
        if (!PENDING.add(sec)) return;
        android.os.Handler h = main;
        if (h == null) {
            android.os.Looper ml = android.os.Looper.getMainLooper();
            if (ml == null) {
                LAST.put(sec, now);
                PENDING.remove(sec);
                dispatchSection(sec);
                return;
            }
            main = h = new android.os.Handler(ml);
        }
        h.postDelayed(() -> {
            LAST.put(sec, android.os.SystemClock.uptimeMillis());
            PENDING.remove(sec);
            dispatchSection(sec);
        }, Math.max(1, last + WINDOW - now));
    }

    private static final java.util.List<java.util.function.Consumer<String>> SUBS =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /** 订阅配置变更（键名去掉 persist.land.）；即时通知沿用来源线程，合并通知在主线程回调。 */
    static void subscribe(java.util.function.Consumer<String> c) {
        SUBS.add(c);
    }

    static String key(String prop) {
        if (prop == null) return "";
        return prop.startsWith(PREFIX) ? prop.substring(PREFIX.length()) : prop;
    }

    static String get(String prop, String def) {
        SharedPreferences p = prefs;
        if (p == null) return def;
        try {
            String k = key(prop), sec = Pack.section(k);
            if (sec != null && "1".equals(p.getString("copy_" + sec, "0"))) {
                String v = p.getString(Pack.PK + k, null);
                if (v != null && (!v.isEmpty() || Pack.allowsEmpty(k))) return v;
            }
            String v = p.getString(k, null);
            return v == null || v.isEmpty() ? def : v;
        } catch (Throwable t) {
            return def;
        }
    }
}
