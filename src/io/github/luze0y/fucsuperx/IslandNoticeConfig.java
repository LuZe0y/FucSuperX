package io.github.luze0y.fucsuperx;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 普通通知上原子岛：跨进程共享配置、协议常量、JSON v2 编解码与纯工具方法。
 *
 * 严禁在此类 import 任何 android.view / android.widget / android.graphics 或 XposedModule 类，
 * 以确保模块设置页进程与所有作用域进程均可零开销、零风险加载。
 */
final class IslandNoticeConfig {
    static final String TAG = "FucSuperX";

    // ===== 固定共享配置契约（与 IslandPage / IslandNoticeAppsPage / Poster / Renderer 严格一致）=====
    static final String PROP_ON = "persist.land.island_noti_on";
    static final String PROP_MODE = "persist.land.island_noti_mode";
    static final String PROP_PKGS = "persist.land.island_noti_pkgs";
    static final String PROP_AUTO_HIDE = "persist.land.island_noti_auto_hide";
    static final String PROP_DURATION = "persist.land.island_noti_duration";
    static final String PROP_SUPPRESS_HU = "persist.land.island_noti_suppress_hu";
    static final String PROP_BIG_CARD = "persist.land.island_noti_big_card";
    static final String PROP_LOCKSCREEN = "persist.land.island_noti_lockscreen";

    static final String MODE_ALL = "all";
    static final String MODE_CUSTOM = "custom";

    static final int DURATION_MIN = 3;
    static final int DURATION_MAX = 15;
    static final int DURATION_DEF = 5;

    // ===== 跨进程胶囊协议常量 =====
    static final String ID_PREFIX = "fsx_noti_";
    /** 所有普通通知合并为单一固定胶囊 ID，杜绝触发系统主+副双胶囊。 */
    static final String GROUP_ISLAND_ID = ID_PREFIX + "group";

    static final int LEFT_TEMPLATE_ICON_TEXT = 1; // 左翼：图标 + 单行文字（双岛自动收起文字保留图标）
    static final int LEFT_TEMPLATE_ICON = 101;    // 左翼：仅图标（短单段文案 / 3+ 合并多图标+数量标记）
    static final int RIGHT_TEMPLATE_TEXT = 102;   // 右翼：单行文字

    static final int MAX_BIG_CARD_ITEMS = 4;
    static final int ICON_MAX_PX = 96;

    static final int PAYLOAD_TITLE_MAX_LEN = 160;
    static final int PAYLOAD_BODY_MAX_LEN = 600;
    static final int PAYLOAD_APP_MAX_LEN = 64;
    static final int ITEM_TITLE_MAX_LEN = 80;
    static final int ITEM_BODY_MAX_LEN = 160;
    static final int ITEM_APP_MAX_LEN = 40;

    private static final Set<String> IGNORED_SYSTEM_PKGS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "android",
            "com.android.systemui",
            "com.vivo.systemuiplugin",
            "com.google.android.setupwizard",
            "com.android.incallui",
            "com.android.egg"
    )));

    interface ConfigListener {
        void onConfigChanged(Snapshot prev, Snapshot next);
    }

    static final class Snapshot {
        static final Snapshot DISABLED = new Snapshot(
                false, false, true, Collections.emptySet(),
                true, DURATION_DEF, true, true, false);

        final boolean on;
        final boolean allowAll;
        final boolean custom;
        final Set<String> pkgs;
        final boolean autoHide;
        final int durationSec;
        final boolean suppressHu;
        final boolean bigCard;
        final boolean lockscreen;

        Snapshot(boolean on, boolean allowAll, boolean custom, Set<String> pkgs,
                 boolean autoHide, int durationSec, boolean suppressHu,
                 boolean bigCard, boolean lockscreen) {
            this.on = on;
            this.allowAll = allowAll;
            this.custom = custom;
            this.pkgs = pkgs;
            this.autoHide = autoHide;
            this.durationSec = durationSec;
            this.suppressHu = suppressHu;
            this.bigCard = bigCard;
            this.lockscreen = lockscreen;
        }
    }

    static final class CardItem {
        final String pkg;
        final String appName;
        final String title;
        final String body;
        final long whenMs;

        CardItem(String pkg, String appName, String title, String body, long whenMs) {
            this.pkg = pkg == null ? "" : pkg;
            this.appName = appName == null ? "" : appName;
            this.title = title == null ? "" : title;
            this.body = body == null ? "" : body;
            this.whenMs = whenMs;
        }
    }

    static final class GroupPayload {
        final int count;
        final String appName;
        final String title;
        final String body;
        final long whenMs;
        final String pkg;
        final String icon1Pkg;
        final String icon2Pkg;
        final int icon2Idx;
        final List<CardItem> items;

        GroupPayload(int count, String appName, String title, String body, long whenMs,
                     String pkg, String icon1Pkg, String icon2Pkg, int icon2Idx, List<CardItem> items) {
            this.count = count;
            this.appName = appName == null ? "" : appName;
            this.title = title == null ? "" : title;
            this.body = body == null ? "" : body;
            this.whenMs = whenMs;
            this.pkg = pkg == null ? "" : pkg;
            this.icon1Pkg = icon1Pkg == null ? "" : icon1Pkg;
            this.icon2Pkg = icon2Pkg == null ? "" : icon2Pkg;
            this.icon2Idx = icon2Idx;
            this.items = items == null || items.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(items);
        }
    }

    private static volatile Snapshot snapshot = Snapshot.DISABLED;
    private static final AtomicBoolean SUBSCRIBED = new AtomicBoolean(false);
    private static final CopyOnWriteArrayList<ConfigListener> LISTENERS = new CopyOnWriteArrayList<>();

    private IslandNoticeConfig() {
    }

    /** 初始化内存快照并订阅远程偏好（幂等，严禁在 system_server 调用）。 */
    static void init() {
        reload();
        if (SUBSCRIBED.compareAndSet(false, true)) {
            Conf.subscribe(k -> {
                if (k != null && k.startsWith("island_noti_")) {
                    Snapshot prev = snapshot;
                    reload();
                    Snapshot next = snapshot;
                    Log.i(TAG, "[IslandNotice] config updated: key=" + k
                            + " on=" + next.on
                            + " mode=" + (next.allowAll ? MODE_ALL : MODE_CUSTOM)
                            + " pkgs=" + next.pkgs.size()
                            + " autoHide=" + next.autoHide
                            + " dur=" + next.durationSec
                            + " suppressHu=" + next.suppressHu
                            + " bigCard=" + next.bigCard
                            + " lock=" + next.lockscreen);
                    for (ConfigListener listener : LISTENERS) {
                        try {
                            listener.onConfigChanged(prev, next);
                        } catch (Throwable t) {
                            Log.w(TAG, "[IslandNotice] config listener failed", t);
                        }
                    }
                }
            });
        }
    }

    /** 注册配置变更监听（幂等防重，供 Poster 在关闭或参数变更时立刻同步已发胶囊）。 */
    static void addListener(ConfigListener listener) {
        if (listener != null) {
            LISTENERS.addIfAbsent(listener);
        }
    }

    /** 返回当前不可变配置快照（单次 volatile 读取，无锁无 IO）。 */
    static Snapshot current() {
        return snapshot;
    }

    /** 从 Conf 重新加载不可变快照并原子替换。 */
    static void reload() {
        try {
            updateSnapshot(
                    Conf.get(PROP_ON, "0"),
                    Conf.get(PROP_MODE, MODE_CUSTOM),
                    Conf.get(PROP_PKGS, ""),
                    Conf.get(PROP_AUTO_HIDE, "1"),
                    Conf.get(PROP_DURATION, String.valueOf(DURATION_DEF)),
                    Conf.get(PROP_SUPPRESS_HU, "1"),
                    Conf.get(PROP_BIG_CARD, "1"),
                    Conf.get(PROP_LOCKSCREEN, "0")
            );
        } catch (Throwable t) {
            Log.w(TAG, "[IslandNotice] reload failed, keeping previous snapshot", t);
        }
    }

    /** 根据原始字符串构建不可变快照（无 UI 依赖）。 */
    static void updateSnapshot(String onRaw, String modeRaw, String pkgsRaw,
                               String autoHideRaw, String durationRaw,
                               String suppressHuRaw, String bigCardRaw,
                               String lockscreenRaw) {
        boolean on = parseBool(onRaw, false);
        if (!on) {
            snapshot = Snapshot.DISABLED;
            return;
        }
        String modeTrim = modeRaw == null ? "" : modeRaw.trim();
        boolean allowAll = MODE_ALL.equalsIgnoreCase(modeTrim);
        boolean custom = !allowAll;
        Set<String> pkgs = custom ? parsePkgs(pkgsRaw) : Collections.emptySet();
        boolean autoHide = parseBool(autoHideRaw, true);
        int durationSec = parseDuration(durationRaw);
        boolean suppressHu = parseBool(suppressHuRaw, true);
        boolean bigCard = parseBool(bigCardRaw, true);
        boolean lockscreen = parseBool(lockscreenRaw, false);
        snapshot = new Snapshot(true, allowAll, custom, pkgs,
                autoHide, durationSec, suppressHu, bigCard, lockscreen);
    }

    private static boolean parseBool(String raw, boolean def) {
        if (raw == null) return def;
        String t = raw.trim();
        if (t.isEmpty()) return def;
        if ("1".equals(t) || "true".equalsIgnoreCase(t)) return true;
        if ("0".equals(t) || "false".equalsIgnoreCase(t)) return false;
        return def;
    }

    private static int parseDuration(String raw) {
        if (raw == null) return DURATION_DEF;
        try {
            int v = Integer.parseInt(raw.trim());
            return Math.max(DURATION_MIN, Math.min(DURATION_MAX, v));
        } catch (Throwable ignored) {
            return DURATION_DEF;
        }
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

    /** 排除系统底层黑名单包（保留 com.android.shell 便于真机测试）。 */
    static boolean isIgnoredSystemPkg(String pkg) {
        if (pkg == null) return true;
        String trimmed = pkg.trim();
        return trimmed.isEmpty() || IGNORED_SYSTEM_PKGS.contains(trimmed);
    }

    /** 编码跨进程 businessFeature JSON v2 载体。 */
    static String encodeGroupPayload(GroupPayload payload) {
        if (payload == null) return "";
        try {
            JSONObject obj = new JSONObject();
            obj.put("v", 2);
            obj.put("count", payload.count);
            obj.put("app", truncate(payload.appName, PAYLOAD_APP_MAX_LEN));
            obj.put("title", truncate(payload.title, PAYLOAD_TITLE_MAX_LEN));
            obj.put("body", truncate(payload.body, PAYLOAD_BODY_MAX_LEN));
            obj.put("when", payload.whenMs);
            obj.put("pkg", payload.pkg);
            if (payload.count >= 2) {
                obj.put("icon1Pkg", payload.icon1Pkg);
                obj.put("icon2Pkg", payload.icon2Pkg);
                obj.put("icon2Idx", payload.icon2Idx);
                JSONArray arr = new JSONArray();
                int limit = Math.min(payload.items.size(), MAX_BIG_CARD_ITEMS);
                for (int i = 0; i < limit; i++) {
                    CardItem item = payload.items.get(i);
                    JSONObject itemObj = new JSONObject();
                    itemObj.put("pkg", item.pkg);
                    itemObj.put("app", truncate(item.appName, ITEM_APP_MAX_LEN));
                    itemObj.put("title", truncate(item.title, ITEM_TITLE_MAX_LEN));
                    itemObj.put("body", truncate(item.body, ITEM_BODY_MAX_LEN));
                    itemObj.put("when", item.whenMs);
                    arr.put(itemObj);
                }
                obj.put("items", arr);
            }
            return obj.toString();
        } catch (Throwable t) {
            Log.w(TAG, "[IslandNotice] encodeGroupPayload failed", t);
            return "";
        }
    }

    /** 解码跨进程 businessFeature JSON v2 载体；格式无效时返回 null。 */
    static GroupPayload decodeGroupPayload(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try {
            JSONObject obj = new JSONObject(raw);
            int count = obj.optInt("count", 1);
            String app = obj.optString("app", "");
            String title = obj.optString("title", "");
            String body = obj.optString("body", "");
            long when = obj.optLong("when", 0L);
            String pkg = obj.optString("pkg", "");
            String icon1Pkg = obj.optString("icon1Pkg", pkg);
            String icon2Pkg = obj.optString("icon2Pkg", "");
            int icon2Idx = obj.optInt("icon2Idx", 1);
            List<CardItem> items = new ArrayList<>();
            JSONArray arr = obj.optJSONArray("items");
            if (arr != null) {
                int len = Math.min(arr.length(), MAX_BIG_CARD_ITEMS);
                for (int i = 0; i < len; i++) {
                    JSONObject it = arr.optJSONObject(i);
                    if (it == null) continue;
                    items.add(new CardItem(
                            it.optString("pkg", ""),
                            it.optString("app", ""),
                            it.optString("title", ""),
                            it.optString("body", ""),
                            it.optLong("when", 0L)
                    ));
                }
            }
            return new GroupPayload(count, app, title, body, when, pkg, icon1Pkg, icon2Pkg, icon2Idx, items);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ===== 通用文本与反射工具（零 UI 依赖）=====

    static String cleanSingleLine(CharSequence cs) {
        if (cs == null) return "";
        String s = cs.toString().replace('\r', ' ').replace('\n', ' ').trim();
        return s.replaceAll("\\s{2,}", " ");
    }

    static String cleanMultiLine(CharSequence cs) {
        if (cs == null) return "";
        String[] lines = cs.toString().replace("\r\n", "\n").replace('\r', '\n').split("\n");
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(trimmed);
        }
        return sb.toString();
    }

    static String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) return s == null ? "" : s;
        return s.substring(0, Math.max(0, maxLen - 1)) + "…";
    }

    static Field findField(Class<?> c, String name) {
        for (; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    static Method findMethod(Class<?> c, String name, Class<?>... types) {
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

    static Method requireMethod(Class<?> c, String name, Class<?>... types) throws NoSuchMethodException {
        Method m = findMethod(c, name, types);
        if (m == null) {
            throw new NoSuchMethodException(c.getName() + "." + name);
        }
        return m;
    }
}
