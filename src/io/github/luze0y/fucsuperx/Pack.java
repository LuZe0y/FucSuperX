package io.github.luze0y.fucsuperx;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 「抄作业」参数包：原子岛 / 系统液态玻璃 / 通知中心 / 状态栏四组功能参数，包含各功能开关。
 * 本机校准、诊断、界面语言、系统更新策略、设置入口和图片文件由本机管理。
 *
 * 分享码是明文：「咕嘎」后面跟着与默认值不同的参数，每项写成 编号=值，用空格分隔，例如
 *   咕嘎 i7=0.05 s2=0.80 n2=2.40
 * 编号 = 分组字母（i 原子岛 / s 系统液态玻璃 / n 通知中心 / b 状态栏）+ 该参数在分组里的序号（从 1 开始，见 KEYS）。
 * 没写出来的参数就是默认值，所以全部默认时分享码只有「咕嘎」两个字。应用列表在分享码中以 + 分隔。
 * 一个参数包总是包含所有分组的全部参数。KEYS 的顺序就是编号：新增参数只能追加在所在分组末尾，
 * 旧分享码里没有的新参数按默认值处理；不认识的编号（来自更新的版本）忽略并计数。
 *
 * 使用中的参数包存在远程偏好 pk_<键>；copy_<分组>=1 时 Conf.get / 模块界面对该分组的键优先取参数包里的值，
 * 模块界面的修改也写进参数包，用户自己的设置不动。
 */
final class Pack {
    static final String PK = "pk_", MAGIC = "咕嘎";
    static final String[] SECTIONS = {"island", "sysglass", "nc", "sb"};
    static final String[] NAMES = {"原子岛", "系统液态玻璃", "通知中心", "状态栏"};
    private static final String LETTERS = "isnb";
    /** 每个分组可能涉及多个订阅者；切换或合并通知时逐一通知各配置域。 */
    private static final List<List<String>> TRIGGERS = List.of(
            List.of("island_glass_transparency", "island_left_shift", "island_noti_on", "island_wl_on"),
            List.of("sysglass_tint", "sysglass_bg_no_scale", "nc_dark_glass", "dock_on", "widget_on"),
            List.of("nc_clock_scale", "nc_background_mode"),
            List.of("sb_capsule_tint"));

    /** 各分组可分享的键与默认值（与模块界面一致）。顺序即分享码编号，只能在末尾追加；空键为已废弃槽位的墓碑。 */
    static final String[][][] KEYS = {
            {
                    {"", ""}, {"", ""}, {"", ""}, {"", ""}, {"", ""},
                    {"island_glass_fps", "0"}, {"island_glass_blur", "0.11"},
                    {"island_glass_refr", "55"}, {"island_glass_refr_r", "22"},
                    {"island_glass_transparency", "68"}, {"island_glass_sat", "38"},
                    {"island_glass_light", "0.14"}, {"island_glass_light_w", "5"},
                    {"island_glass_auto_invert", "0"}, {"island_left_shift", "auto"},
                    {"island_glass_adaptive", "1"}, {"island_glass_monet", "1"},
                    // Append only: keep all existing share-code numbers stable.
                    {"island_glass_on", "1"},
                    {"island_noti_on", "0"}, {"island_noti_mode", "custom"}, {"island_noti_pkgs", ""},
                    {"island_noti_auto_hide", "1"}, {"island_noti_duration", "5"},
                    {"island_noti_suppress_hu", "1"}, {"island_noti_big_card", "1"},
                    {"island_noti_lockscreen", "0"}, {"island_noti_priority", "low"},
                    {"island_wl_on", "0"}, {"island_wl_mode", "all"}, {"island_wl_pkgs", ""},
            },
            {
                    {"sysglass_excl_other", "1"}, {"sysglass_tint", "1"}, {"sysglass_blur", "1"},
                    {"sysglass_sat", "1"}, {"sysglass_alpha", "1"}, {"sysglass_zero_tint", "1"},
                    {"sysglass_zero_blur", "1"}, {"sysglass_bg_blur", "1"}, {"sysglass_refr", "1"},
                    {"sysglass_refr_r", "1"}, {"sysglass_light", "1"}, {"sysglass_light_w", "1"},
                    {"sysglass_panel_fps", PanelBlurFps.SYSTEM}, {"sysglass_apps", "0"},
                    {"hiboard_blur_percent", "100"},
                    {"sysglass", "1"}, {"sysglass_bg_no_scale", "1"},
                    {"nc_dark_glass", "0"}, {"cc_dark_glass", "0"}, {"panel_dark_glass_depth", "50"},
                    {"dock_on", "0"}, {"dock_tint", "1"}, {"dock_alpha", "1"}, {"dock_blur", "1"},
                    {"widget_on", "0"}, {"widget_alpha", "1"},
                    {"widget_text_on_dark", "auto"}, {"widget_text_on_light", "auto"},
            },
            {
                    {"nc_bigclock", "1"}, {"nc_clock_scale", "2"}, {"nc_clock_offset", "42"},
                    {"nc_clock_font", "sys"}, {"nc_clock_wght", "-1"}, {"nc_land_split", "1"},
                    {"nc_land_side", "left"}, {"nc_top_blur", "1"},
                    {"nc_top_blur_ext", "40"}, {"nc_top_blur_fade", "60"},
                    {"nc_date_oneline", "1"},
                    {"nc_date_lunar", "0"}, {"nc_notify_gap", "0"}, {"nc_text_glass", "0"},
                    {"nc_text_glass_tint", "1"}, {"nc_text_glass_blur", "1"},
                    {"nc_text_glass_sat", "1"}, {"nc_text_glass_alpha", "1"},
                    {"nc_text_glass_refr", "1"}, {"nc_text_glass_refr_r", "1"},
                    {"nc_text_glass_light", "1"}, {"nc_text_glass_light_w", "1"},
                    {"nc_background_mode", "system"}, {"nc_background_sync_cc", "0"},
            },
            {
                    {"sb_capsule_h", "32"}, {"sb_capsule_ring", "32"},
                    {"sb_capsule_tone", "auto"}, {"sb_capsule_tint", "0"}, {"sb_capsule_blur", "0"},
                    {"sb_capsule_sat", "20"}, {"sb_capsule_alpha", "1"}, {"sb_capsule_refr", "300"},
                    {"sb_capsule_refr_r", "24"}, {"sb_capsule_light", "0.5"}, {"sb_capsule_light_w", "2"},
                    {"sb_capsule_clock_hide", "0"}, {"sb_capsule_speed", "1"}, {"sb_capsule_temp", "1"},
                    {"sb_capsule_color", "0"}, {"sb_capsule_text", "1"}, {"sb_capsule_bg", "0"},
                    {"sb_capsule_style", "1"}, {"sb_capsule_ring_w", "1"}, {"sb_capsule_dot_w", "1"},
                    {"sb_capsule_form", "RING"}, {"sb_capsule_zone_top", "LEVEL"},
                    {"sb_capsule_zone_mid", "WIFI"}, {"sb_capsule_zone_bot", "SIGNAL"},
                    {"sb_capsule_keyguard", "0"},
                    {"sb_capsule_dual_wifi", "1"},
                    {"sb_capsule_speed_style", "custom"},
                    {"sb_capsule_drain", "AUTO"},
                    // Append only: existing shared codes reference the keys by index.
                    {"sb_capsule_zone_top_size", "100"}, {"sb_capsule_zone_mid_size", "100"},
                    {"sb_capsule_zone_bot_size", "100"},
                    {"sb_capsule_corner_roundness", "60"},
                    {"sb_capsule_zone_upper", "NONE"}, {"sb_capsule_zone_upper_size", "100"},
                    {"sb_capsule_ios_all", "100"}, {"sb_capsule_ios_signal", "100"},
                    {"sb_capsule_ios_wifi", "100"}, {"sb_capsule_ios_rat", "100"},
                    {"sb_capsule_ios_battery", "100"}, {"sb_capsule_ios_signal_wifi", "0"},
                    {"sb_capsule_ios_wifi_battery", "0"}, {"sb_capsule_ios_signal_rat", "0"},
                    {"sb_capsule_ios_rat_battery", "0"}, {"sb_capsule_ios_type", "1"},
                    {"sb_capsule_ios_percent", "1"}, {"sb_capsule_ios_bolt", "1"},
                    {"sb_capsule_ios_roaming", "0"}, {"sb_capsule_ios_readouts", "0"},
                    {"sb_capsule_ios_inset", "0"}, {"sb_capsule_ios_offset", "0"},
                    {"sb_capsule_ios_rat_weight", "650"}, {"sb_capsule_ios_battery_weight", "700"},
                    {"sb_capsule_ios_clock_size", "0"}, {"sb_capsule_ios_clock_weight", "0"},
                    {"sb_capsule_ios_clock_x", "0"}, {"sb_capsule_ios_clock_y", "0"},
                    {"sb_capsule_ios_clock_status", "0"},
                    {"sb_capsule_ios_battery_style", "classic"}, {"sb_capsule_ios_outline_percent", "0"},
                    // b60–b67: b35–b59 are already used by the iOS layout.
                    {"sb_capsule_gap", "-4"},
                    {"sb_capsule_wifi_style", "ROUNDED"},
                    {"sb_capsule", "1"}, {"sb_capsule_merge_vpn", "0"},
                    {"sb_signal_stack", "0"}, {"sb_signal_stack_hide_type", "0"},
                    {"sb_signal_stack_type_scale", "100"}, {"sb_signal_stack_type_font", "sys"},
            },
    };

    private static final Pattern VAL = Pattern.compile("[A-Za-z0-9._-]{1,32}");
    private static final Pattern COLOR = Pattern.compile("#[0-9A-Fa-f]{6}");
    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)+");
    // Read a complete value before validating it, so malformed or long values cannot be truncated into valid ones.
    private static final Pattern ITEM = Pattern.compile("(?<![A-Za-z0-9_])([A-Za-z])(\\d+)\\s*[=＝]\\s*([^\\s,;，；]+)");
    private static final int MAX_PACKAGE_LIST_LENGTH = 262144;
    private static final Map<String, String> SEC = new HashMap<>();

    static {
        for (int i = 0; i < KEYS.length; i++) {
            for (String[] kd : KEYS[i]) {
                if (!kd[0].isEmpty()) SEC.put(kd[0], SECTIONS[i]);
            }
        }
    }

    private Pack() {
    }

    /** 键（去掉 persist.land. 前缀）所属分组；不可分享的键返回 null。 */
    static String section(String key) {
        return SEC.get(key);
    }

    static List<String> triggers(String sec) {
        for (int i = 0; i < SECTIONS.length; i++) if (SECTIONS[i].equals(sec)) return TRIGGERS.get(i);
        return List.of();
    }

    static boolean allowsEmpty(String key) {
        return "island_noti_pkgs".equals(key) || "island_wl_pkgs".equals(key);
    }

    static boolean validValue(String key, String v) {
        if (v == null) return false;
        if (allowsEmpty(key)) {
            if (v.length() > MAX_PACKAGE_LIST_LENGTH) return false;
            if (v.isEmpty()) return true;
            for (String pkg : v.split(",", -1)) {
                if (pkg.length() > 255 || !PACKAGE.matcher(pkg).matches()) return false;
            }
            return true;
        }
        if ("widget_text_on_dark".equals(key) || "widget_text_on_light".equals(key)) {
            return "auto".equals(v) || COLOR.matcher(v).matches();
        }
        return VAL.matcher(v).matches();
    }

    /** 两个值是否等价（数值按大小比较，1 与 1.00 相同）。 */
    private static boolean same(String a, String b) {
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        try {
            double da = Double.parseDouble(a), db = Double.parseDouble(b);
            return Double.isFinite(da) && Double.isFinite(db) && da == db;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** values：键 -> 值。只写出与默认值不同的参数；缺失或不合法的按默认值处理。 */
    static String encode(Map<String, String> values) {
        if (values == null) return MAGIC;
        StringBuilder b = new StringBuilder(MAGIC);
        for (int i = 0; i < KEYS.length; i++) {
            for (int j = 0; j < KEYS[i].length; j++) {
                String key = KEYS[i][j][0];
                if (key.isEmpty()) continue;
                String v = values.get(key);
                if (!validValue(key, v) || same(v, KEYS[i][j][1])) continue;
                b.append(' ').append(LETTERS.charAt(i)).append(j + 1).append('=')
                        .append(allowsEmpty(key) ? v.replace(',', '+') : v);
            }
        }
        return b.toString();
    }

    /** 文本里是否带着分享码。 */
    static boolean looksLike(String text) {
        return text != null && text.contains(MAGIC);
    }

    static final class Parsed {
        final Map<String, String> values = new LinkedHashMap<>();
        final int[] counts = new int[SECTIONS.length];
        /** 与默认值不同的参数个数。 */
        int changed;
        int skipped;

        List<String> sections() {
            List<String> r = new ArrayList<>();
            for (int i = 0; i < SECTIONS.length; i++) if (counts[i] > 0) r.add(SECTIONS[i]);
            return r;
        }
    }

    /** 各分组项数的简述，例如「原子岛 9 · 通知中心 6」。 */
    static String summary(int[] counts) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < SECTIONS.length; i++) {
            if (counts[i] <= 0) continue;
            if (b.length() > 0) b.append(" · ");
            b.append(NAMES[i]).append(' ').append(counts[i]);
        }
        return b.length() == 0 ? "空" : b.toString();
    }

    // lhsjwz 的 4.3.2 分支将 b35–b42 用于间距、Wi-Fi、胶囊和双卡。
    // 仅在值域能区分时迁移整组。单独的 b40=1 也可能是 iOS 间距，优先保留本地含义。
    private static boolean contributorBarCodes(Matcher items) {
        boolean legacy = false;
        while (items.find()) {
            if (!"b".equalsIgnoreCase(items.group(1))) continue;
            int id;
            try { id = Integer.parseInt(items.group(2)); }
            catch (NumberFormatException ignored) { continue; }
            String v = items.group(3);
            if ((id == 18 && "5".equals(v)) || (id >= 43 && id <= 67)) return false;
            if (id < 35 || id > 42 || !VAL.matcher(v).matches()) continue;
            if (id == 36 && ("ROUNDED".equals(v) || "XIAOMI".equals(v) || "VIVO".equals(v))) legacy = true;
            if (id == 42 && ("sys".equals(v) || "lock".equals(v) || v.startsWith("vivoSans"))) legacy = true;
            try {
                float value = Float.parseFloat(v);
                if (id <= 39 && value >= 70 && value <= 130) return false;
                if (id == 35 && value >= -12 && value <= 12
                        || id >= 37 && id <= 39 && (value == 0 || value == 1)
                        || id == 41 && value >= 80 && value <= 120) legacy = true;
            } catch (NumberFormatException ignored) { }
        }
        return legacy;
    }

    /**
     * 解析分享码：取「咕嘎」之后的全部 编号=值（允许前后有其他文字、换行或逗号分隔），
     * 其余参数按默认值。不认识的编号、不合法的值计入 skipped。
     */
    static Parsed parse(String text) {
        int at = text == null ? -1 : text.indexOf(MAGIC);
        if (at < 0) throw new IllegalArgumentException("没有找到以「" + MAGIC + "」开头的分享码");
        Parsed p = new Parsed();
        for (int i = 0; i < KEYS.length; i++) {
            int active = 0;
            for (String[] kd : KEYS[i]) {
                if (kd[0].isEmpty()) continue;
                p.values.put(kd[0], kd[1]);
                active++;
            }
            p.counts[i] = active;
        }
        Matcher m = ITEM.matcher(text.substring(at + MAGIC.length()));
        boolean migrateBar = contributorBarCodes(m);
        m.reset();
        while (m.find()) {
            int sec = LETTERS.indexOf(Character.toLowerCase(m.group(1).charAt(0)));
            int idx;
            try { idx = Integer.parseInt(m.group(2)) - 1; }
            catch (NumberFormatException e) { p.skipped++; continue; }
            if (migrateBar && sec == 3 && idx >= 34 && idx <= 41) idx += 25;
            if (sec < 0 || idx < 0 || idx >= KEYS[sec].length || KEYS[sec][idx][0].isEmpty()) { // 来自更新的版本或已废弃槽位
                p.skipped++;
                continue;
            }
            String key = KEYS[sec][idx][0];
            String value = allowsEmpty(key) ? m.group(3).replace('+', ',') : m.group(3);
            if (!validValue(key, value)) { p.skipped++; continue; }
            p.values.put(key, value);
        }
        for (String[][] section : KEYS) {
            for (String[] kd : section) {
                if (kd[0].isEmpty()) continue;
                if (!same(p.values.get(kd[0]), kd[1])) p.changed++;
            }
        }
        return p;
    }
}
