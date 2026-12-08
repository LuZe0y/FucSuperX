package io.github.luze0y.fucsuperx;

import android.app.ActivityManager;
import android.app.TaskInfo;
import android.content.ComponentName;
import android.content.Context;
import android.os.UserHandle;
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
import java.util.Locale;
import java.util.Objects;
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
    static final String PROP_PRIORITY = "persist.land.island_noti_priority";

    static final String MODE_ALL = "all";
    static final String MODE_CUSTOM = "custom";

    /** 普通通知岛相对实况/音乐岛的优先级档位（与 IslandPage 共享契约）。 */
    static final String PRIO_HIGH = "high";         // priority = 2，高于实况
    static final String PRIO_BALANCED = "balanced"; // priority = 3，与实况同级 / 最新优先
    static final String PRIO_LOW = "low";           // priority = 4，默认，低于实况
    static final String PRIO_LOWEST = "lowest";     // priority = 5，最低，低于实况与音乐

    static final int PRIORITY_LEVEL_HIGH = 2;
    static final int PRIORITY_LEVEL_BALANCED = 3;
    static final int PRIORITY_LEVEL_LOW = 4;
    static final int PRIORITY_LEVEL_LOWEST = 5;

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
                true, DURATION_DEF, true, true, false, PRIO_LOW);

        final boolean on;
        final boolean allowAll;
        final boolean custom;
        final Set<String> pkgs;
        final boolean autoHide;
        final int durationSec;
        final boolean suppressHu;
        final boolean bigCard;
        final boolean lockscreen;
        final String priorityMode;

        Snapshot(boolean on, boolean allowAll, boolean custom, Set<String> pkgs,
                 boolean autoHide, int durationSec, boolean suppressHu,
                 boolean bigCard, boolean lockscreen, String priorityMode) {
            this.on = on;
            this.allowAll = allowAll;
            this.custom = custom;
            this.pkgs = pkgs;
            this.autoHide = autoHide;
            this.durationSec = durationSec;
            this.suppressHu = suppressHu;
            this.bigCard = bigCard;
            this.lockscreen = lockscreen;
            this.priorityMode = normalizePriorityMode(priorityMode);
        }

        int priorityLevel() {
            return priorityLevelFor(priorityMode);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Snapshot)) return false;
            Snapshot other = (Snapshot) o;
            return on == other.on
                    && allowAll == other.allowAll
                    && custom == other.custom
                    && autoHide == other.autoHide
                    && durationSec == other.durationSec
                    && suppressHu == other.suppressHu
                    && bigCard == other.bigCard
                    && lockscreen == other.lockscreen
                    && priorityMode.equals(other.priorityMode)
                    && Objects.equals(pkgs, other.pkgs);
        }

        @Override
        public int hashCode() {
            return Objects.hash(on, allowAll, custom, pkgs, autoHide, durationSec,
                    suppressHu, bigCard, lockscreen, priorityMode);
        }
    }

    static final class CardItem {
        final String pkg;
        final int userId;
        final String appName;
        final String title;
        final String body;
        final long whenMs;

        CardItem(String pkg, String appName, String title, String body, long whenMs) {
            this(pkg, 0, appName, title, body, whenMs);
        }

        CardItem(String pkg, int userId, String appName, String title, String body, long whenMs) {
            this.pkg = pkg == null ? "" : pkg;
            this.userId = Math.max(0, userId);
            this.appName = appName == null ? "" : appName;
            this.title = title == null ? "" : title;
            this.body = body == null ? "" : body;
            this.whenMs = whenMs;
        }
    }

    /** 前台可见任务快照（用于精确比对 pkg + userId，兼容应用分身 999 / XSpace 666）。 */
    static final class VisibleTask {
        final String topPkg;
        final String basePkg;
        final int userId;

        VisibleTask(String topPkg, String basePkg, int userId) {
            this.topPkg = topPkg == null ? "" : topPkg;
            this.basePkg = basePkg == null ? "" : basePkg;
            this.userId = userId;
        }

        boolean matchesPackage(String pkg) {
            if (pkg == null || pkg.isEmpty()) return false;
            return pkg.equals(topPkg) || pkg.equals(basePkg);
        }

        boolean matches(String pkg, int uid) {
            return userId == uid && matchesPackage(pkg);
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

    private static volatile Method mUserHandleOf;
    private static volatile boolean userHandleOfResolved;
    private static volatile Method mAtmGetService;
    private static volatile boolean atmGetServiceResolved;
    private static volatile Method mAtmGetTasks4;
    private static volatile Method mAtmGetTasks3;
    private static volatile boolean atmGetTasksResolved;
    private static volatile Field fTaskUserId;
    private static volatile Field fTaskIsVisible;
    private static volatile Method mTaskIsVisible;
    private static volatile Field fTaskTopActivity;
    private static volatile Field fTaskBaseActivity;
    private static volatile boolean taskFieldsResolved;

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
                            + " lock=" + next.lockscreen
                            + " prio=" + next.priorityMode + "(" + next.priorityLevel() + ")");
                    if (!prev.equals(next)) {
                        for (ConfigListener listener : LISTENERS) {
                            try {
                                listener.onConfigChanged(prev, next);
                            } catch (Throwable t) {
                                Log.w(TAG, "[IslandNotice] config listener failed", t);
                            }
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
                    Conf.get(PROP_LOCKSCREEN, "0"),
                    Conf.get(PROP_PRIORITY, PRIO_LOW)
            );
        } catch (Throwable t) {
            Log.w(TAG, "[IslandNotice] reload failed, keeping previous snapshot", t);
        }
    }

    /** 根据原始字符串构建不可变快照（无 UI 依赖）。 */
    static void updateSnapshot(String onRaw, String modeRaw, String pkgsRaw,
                               String autoHideRaw, String durationRaw,
                               String suppressHuRaw, String bigCardRaw,
                               String lockscreenRaw, String priorityRaw) {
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
        String priorityMode = normalizePriorityMode(priorityRaw);
        snapshot = new Snapshot(true, allowAll, custom, pkgs,
                autoHide, durationSec, suppressHu, bigCard, lockscreen, priorityMode);
    }

    static String normalizePriorityMode(String raw) {
        if (raw == null) return PRIO_LOW;
        String t = raw.trim().toLowerCase(Locale.ROOT);
        if (PRIO_HIGH.equals(t)) return PRIO_HIGH;
        if (PRIO_BALANCED.equals(t)) return PRIO_BALANCED;
        if (PRIO_LOWEST.equals(t)) return PRIO_LOWEST;
        return PRIO_LOW;
    }

    static int priorityLevelFor(String mode) {
        String m = normalizePriorityMode(mode);
        if (PRIO_HIGH.equals(m)) return PRIORITY_LEVEL_HIGH;
        if (PRIO_BALANCED.equals(m)) return PRIORITY_LEVEL_BALANCED;
        if (PRIO_LOWEST.equals(m)) return PRIORITY_LEVEL_LOWEST;
        return PRIORITY_LEVEL_LOW;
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
                    if (item.userId > 0) {
                        itemObj.put("u", item.userId);
                    }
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
                            it.optInt("u", 0),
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

    /** 构造指定 userId 的 UserHandle（优先反射 UserHandle.of，失败回退公开 API）。 */
    static UserHandle userHandleOf(int userId) {
        int safeUid = Math.max(0, userId);
        try {
            if (!userHandleOfResolved) {
                userHandleOfResolved = true;
                mUserHandleOf = findMethod(UserHandle.class, "of", int.class);
            }
            Method m = mUserHandleOf;
            if (m != null) {
                Object res = m.invoke(null, safeUid);
                if (res instanceof UserHandle) return (UserHandle) res;
            }
        } catch (Throwable ignored) {
        }
        try {
            return UserHandle.getUserHandleForUid(safeUid * 100000);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 查询当前前台可见任务列表（含精确 TaskInfo.userId 与 isVisible）。
     * 优先反射 ActivityTaskManager.getService().getTasks(10, true, false, 0)，
     * 失败回退 ActivityManager.getRunningTasks(10)；异常或无法读取 userId/空结果时返回 null。
     */
    static List<VisibleTask> queryVisibleForegroundTasks(Context ctx) {
        List<?> rawTasks = queryRawTasksFromAtm();
        boolean fromRunningTasksFallback = false;
        if (rawTasks == null || rawTasks.isEmpty()) {
            rawTasks = queryRawTasksFromAm(ctx);
            fromRunningTasksFallback = true;
        }
        if (rawTasks == null || rawTasks.isEmpty()) return null;

        List<VisibleTask> out = null;
        for (int i = 0; i < rawTasks.size(); i++) {
            Object task = rawTasks.get(i);
            if (task == null) continue;
            try {
                resolveTaskFieldsIfNeeded(task.getClass());
                Field fUid = fTaskUserId;
                if (fUid == null) continue;

                Boolean vis = readTaskVisible(task);
                if (vis != null) {
                    if (!vis) continue;
                } else if (fromRunningTasksFallback && i > 0) {
                    continue;
                }

                int userId = fUid.getInt(task);
                String topPkg = "";
                String basePkg = "";
                if (task instanceof TaskInfo) {
                    TaskInfo ti = (TaskInfo) task;
                    if (ti.topActivity != null) topPkg = ti.topActivity.getPackageName();
                    if (ti.baseActivity != null) basePkg = ti.baseActivity.getPackageName();
                } else {
                    topPkg = readComponentPkg(fTaskTopActivity, task);
                    basePkg = readComponentPkg(fTaskBaseActivity, task);
                }
                if ((topPkg == null || topPkg.isEmpty()) && (basePkg == null || basePkg.isEmpty())) {
                    continue;
                }
                if (out == null) out = new ArrayList<>(4);
                out.add(new VisibleTask(topPkg, basePkg, userId));
            } catch (Throwable ignored) {
            }
        }
        return (out == null || out.isEmpty()) ? null : out;
    }

    private static List<?> queryRawTasksFromAtm() {
        try {
            if (!atmGetServiceResolved) {
                atmGetServiceResolved = true;
                Class<?> cAtm = Class.forName("android.app.ActivityTaskManager");
                mAtmGetService = findMethod(cAtm, "getService");
            }
            Method mSvc = mAtmGetService;
            if (mSvc == null) return null;
            Object svc = mSvc.invoke(null);
            if (svc == null) return null;
            if (!atmGetTasksResolved) {
                atmGetTasksResolved = true;
                Class<?> cSvc = svc.getClass();
                mAtmGetTasks4 = findMethod(cSvc, "getTasks", int.class, boolean.class, boolean.class, int.class);
                mAtmGetTasks3 = findMethod(cSvc, "getTasks", int.class, boolean.class, boolean.class);
            }
            Object res = null;
            if (mAtmGetTasks4 != null) {
                res = mAtmGetTasks4.invoke(svc, 10, Boolean.TRUE, Boolean.FALSE, 0);
            } else if (mAtmGetTasks3 != null) {
                res = mAtmGetTasks3.invoke(svc, 10, Boolean.TRUE, Boolean.FALSE);
            }
            return res instanceof List<?> ? (List<?>) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static List<?> queryRawTasksFromAm(Context ctx) {
        if (ctx == null) return null;
        try {
            ActivityManager am = ctx.getSystemService(ActivityManager.class);
            if (am == null) return null;
            return am.getRunningTasks(10);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void resolveTaskFieldsIfNeeded(Class<?> taskClass) {
        if (taskFieldsResolved || taskClass == null) return;
        fTaskUserId = findField(taskClass, "userId");
        fTaskIsVisible = findField(taskClass, "isVisible");
        if (fTaskIsVisible == null) {
            mTaskIsVisible = findMethod(taskClass, "isVisible");
        }
        fTaskTopActivity = findField(taskClass, "topActivity");
        fTaskBaseActivity = findField(taskClass, "baseActivity");
        taskFieldsResolved = true;
    }

    private static Boolean readTaskVisible(Object task) {
        try {
            Field f = fTaskIsVisible;
            if (f != null) return f.getBoolean(task);
            Method m = mTaskIsVisible;
            if (m != null) {
                Object v = m.invoke(task);
                if (v instanceof Boolean) return (Boolean) v;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String readComponentPkg(Field f, Object obj) {
        if (f == null || obj == null) return "";
        try {
            Object v = f.get(obj);
            if (v instanceof ComponentName) {
                String p = ((ComponentName) v).getPackageName();
                return p == null ? "" : p;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }
}
