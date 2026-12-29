package io.github.luze0y.fucsuperx;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Host tests for the complete parameter schema, wire format and legacy parameter indices. */
public final class PackSharingTest {
    private static int checks;
    private static final String[] PREVIOUS_KEYS = {
            "|||||island_glass_fps|island_glass_blur|island_glass_refr|island_glass_refr_r|island_glass_transparency|island_glass_sat|island_glass_light|island_glass_light_w|island_glass_auto_invert|island_left_shift|island_glass_adaptive|island_glass_monet",
            "sysglass_excl_other|sysglass_tint|sysglass_blur|sysglass_sat|sysglass_alpha|sysglass_zero_tint|sysglass_zero_blur|sysglass_bg_blur|sysglass_refr|sysglass_refr_r|sysglass_light|sysglass_light_w|sysglass_panel_fps|sysglass_apps|hiboard_blur_percent",
            "nc_bigclock|nc_clock_scale|nc_clock_offset|nc_clock_font|nc_clock_wght|nc_land_split|nc_land_side|nc_top_blur|nc_top_blur_ext|nc_top_blur_fade|nc_date_oneline|nc_date_lunar|nc_notify_gap|nc_text_glass|nc_text_glass_tint|nc_text_glass_blur|nc_text_glass_sat|nc_text_glass_alpha|nc_text_glass_refr|nc_text_glass_refr_r|nc_text_glass_light|nc_text_glass_light_w",
            "sb_capsule_h|sb_capsule_ring|sb_capsule_tone|sb_capsule_tint|sb_capsule_blur|sb_capsule_sat|sb_capsule_alpha|sb_capsule_refr|sb_capsule_refr_r|sb_capsule_light|sb_capsule_light_w|sb_capsule_clock_hide|sb_capsule_speed|sb_capsule_temp|sb_capsule_color|sb_capsule_text|sb_capsule_bg|sb_capsule_style|sb_capsule_ring_w|sb_capsule_dot_w|sb_capsule_form|sb_capsule_zone_top|sb_capsule_zone_mid|sb_capsule_zone_bot|sb_capsule_keyguard|sb_capsule_dual_wifi|sb_capsule_speed_style|sb_capsule_drain|sb_capsule_zone_top_size|sb_capsule_zone_mid_size|sb_capsule_zone_bot_size|sb_capsule_corner_roundness|sb_capsule_zone_upper|sb_capsule_zone_upper_size|sb_capsule_ios_all|sb_capsule_ios_signal|sb_capsule_ios_wifi|sb_capsule_ios_rat|sb_capsule_ios_battery|sb_capsule_ios_signal_wifi|sb_capsule_ios_wifi_battery|sb_capsule_ios_signal_rat|sb_capsule_ios_rat_battery|sb_capsule_ios_type|sb_capsule_ios_percent|sb_capsule_ios_bolt|sb_capsule_ios_roaming|sb_capsule_ios_readouts|sb_capsule_ios_inset|sb_capsule_ios_offset|sb_capsule_ios_rat_weight|sb_capsule_ios_battery_weight|sb_capsule_ios_clock_size|sb_capsule_ios_clock_weight|sb_capsule_ios_clock_x|sb_capsule_ios_clock_y|sb_capsule_ios_clock_status|sb_capsule_ios_battery_style|sb_capsule_ios_outline_percent|sb_capsule_gap|sb_capsule_wifi_style"
    };

    public static void main(String[] args) {
        legacyIndices();
        notificationDomains();
        allParameters();
        specialValues();
        malformedValues();
        System.out.println("PASS: " + checks + " parameter schema and share-code assertions");
    }

    private static void notificationDomains() {
        check(Pack.triggers("island").contains("island_glass_transparency"), "island material and left-shift subscribers refresh");
        check(Pack.triggers("island").contains("island_left_shift"), "left-shift mode refreshes when the island pack is switched");
        check(Pack.triggers("island").contains("island_noti_on"), "ordinary notification subscriber refreshes");
        check(Pack.triggers("island").contains("island_wl_on"), "live-notification whitelist subscriber refreshes");
        for (String key : new String[]{"sysglass_tint", "sysglass_bg_no_scale", "nc_dark_glass", "dock_on", "widget_on"}) {
            check(Pack.triggers("sysglass").contains(key), "system-glass subscriber domain refreshes: " + key);
        }
        check(Pack.triggers("nc").contains("nc_clock_scale"), "notification layout subscribers refresh");
        check(Pack.triggers("nc").contains("nc_background_mode"), "notification background subscriber refreshes");
        check(Pack.triggers("sb").contains("sb_capsule_tint"), "capsule, dual-SIM and left-shift subscribers refresh");
        check(Pack.triggers("unknown").isEmpty(), "unknown sections cannot dispatch configuration events");
    }

    private static void legacyIndices() {
        for (int section = 0; section < PREVIOUS_KEYS.length; section++) {
            String[] previous = PREVIOUS_KEYS[section].split("\\|", -1);
            for (int index = 0; index < previous.length; index++) {
                equal(previous[index], Pack.KEYS[section][index][0], "existing share-code index remains stable");
            }
        }
        Pack.Parsed legacy = Pack.parse("说明：咕嘎 i7=0.05, s2=0.80 n2=2.40 b35=-6 b36=VIVO");
        equal("0.05", legacy.values.get("island_glass_blur"), "legacy island value");
        equal("0.80", legacy.values.get("sysglass_tint"), "legacy system-glass value");
        equal("2.40", legacy.values.get("nc_clock_scale"), "legacy clock value");
        equal("-6", legacy.values.get("sb_capsule_gap"), "legacy gap value");
        equal("VIVO", legacy.values.get("sb_capsule_wifi_style"), "legacy Wi-Fi style");
        equal("auto", legacy.values.get("widget_text_on_dark"), "legacy code gets new defaults");
        equal("", legacy.values.get("island_noti_pkgs"), "legacy code gets an empty application list");
        equal(0, legacy.skipped, "legacy code remains fully recognized");
        Pack.Parsed fork = Pack.parse("咕嘎 b35=-2 b36=XIAOMI b37=0 b38=1 b39=1 b40=1 b41=115 b42=lock");
        equal("咕嘎 b60=-2 b61=XIAOMI b62=0 b63=1 b64=1 b65=1 b66=115 b67=lock",
                Pack.encode(fork.values), "contributor branch codes migrate without changing iOS");
        for (String code : new String[]{"咕嘎 b40=1", "咕嘎 b35=95 b36=110 b40=1 b42=-1",
                "咕嘎 b18=5 b40=1 b58=ios26 b59=right b60=-6 b61=VIVO"}) {
            equal(code, Pack.encode(Pack.parse(code).values), "mainline iOS codes remain stable");
        }
    }

    static Map<String, String> samples() {
        Map<String, String> values = new LinkedHashMap<>();
        for (String[][] section : Pack.KEYS) {
            for (String[] setting : section) {
                if (setting[0].isEmpty()) continue;
                String key = setting[0], def = setting[1];
                String value;
                if (Pack.allowsEmpty(key)) value = "com.example.reader,io.github.example_2.notes";
                else if (key.startsWith("widget_text_")) value = "#Ab12Cd";
                else if (key.equals("island_left_shift")) value = "off";
                else if (key.equals("sb_capsule_tone")) value = "dark";
                else if (key.equals("nc_background_mode")) value = "wallpaper";
                else if (key.equals("sysglass_panel_fps")) value = "display";
                else if (key.equals("sb_capsule_ios_battery_style")) value = "ios26";
                else if (key.startsWith("sb_capsule_ios_") && (def.equals("100") || def.equals("90"))) value = "110";
                else value = switch (def) {
                    case "0" -> "1";
                    case "1" -> "0";
                    case "custom" -> key.endsWith("speed_style") ? "native" : "all";
                    case "all" -> "custom";
                    case "sys" -> "lock";
                    case "left" -> "right";
                    case "RING" -> "CAPSULE";
                    case "LEVEL", "NONE" -> "BOLT";
                    case "WIFI" -> "TYPE";
                    case "SIGNAL" -> "WIFI2";
                    case "AUTO" -> "CW";
                    case "ROUNDED" -> "XIAOMI";
                    case "low" -> "high";
                    default -> "2".equals(def) ? "3" : "2";
                };
                values.put(key, value);
            }
        }
        return values;
    }

    private static void allParameters() {
        Map<String, String> values = samples();
        Set<String> seen = new HashSet<>();
        Pack.Parsed defaults = Pack.parse(Pack.MAGIC);
        for (int section = 0; section < Pack.KEYS.length; section++) {
            for (String[] setting : Pack.KEYS[section]) {
                String key = setting[0];
                if (key.isEmpty()) continue;
                check(seen.add(key), "key belongs to exactly one section");
                equal(Pack.SECTIONS[section], Pack.section(key), "key has the expected section");
                check(Pack.validValue(key, setting[1]), "schema default is valid: " + key);
                equal(setting[1], defaults.values.get(key), "default import: " + key);
                Map<String, String> single = Map.of(key, values.get(key));
                Pack.Parsed parsed = Pack.parse(Pack.encode(single));
                equal(values.get(key), parsed.values.get(key), "individual round trip: " + key);
                equal(1, parsed.changed, "exactly one custom value: " + key);
                equal(0, parsed.skipped, "individual value is recognized");
            }
            for (String trigger : Pack.triggers(Pack.SECTIONS[section])) {
                equal(Pack.SECTIONS[section], Pack.section(trigger), "group notification belongs to its section");
            }
        }
        Pack.Parsed all = Pack.parse(Pack.encode(values));
        equal(values, all.values, "every parameter survives the complete export/import cycle");
        equal(seen.size(), all.changed, "complete export includes every nondefault value");
        equal(0, all.skipped, "complete export has no incompatible values");
        equal(Pack.MAGIC, Pack.encode(defaults.values), "all defaults keep the compact legacy code");
        for (String key : new String[]{"recents_hide_clear", "recents_corner", "recents_corner_radius",
                "sb_capsule_center", "sb_capsule_offset", "sb_burn_in", "sb_burn_in_mode", "sb_burn_in_pkgs",
                "ui_lang", "island_glass_debug",
                "settings_entry", "updater_no_autocheck", "nc_background_image"}) {
            equal(null, Pack.section(key), "documented local setting stays local: " + key);
        }
    }

    private static void specialValues() {
        for (String key : new String[]{"island_noti_pkgs", "island_wl_pkgs"}) {
            check(Pack.validValue(key, ""), "empty app selection is a valid explicit override");
            StringBuilder longList = new StringBuilder();
            for (int i = 0; i < 1000; i++) {
                if (i > 0) longList.append(',');
                longList.append("com.example.application_").append(i);
            }
            String code = Pack.encode(Map.of(key, longList.toString()));
            check(code.contains("+com.example.application_1"), "app lists use a delimiter-safe representation");
            equal(longList.toString(), Pack.parse(code).values.get(key), "1000 selected apps survive without truncation");
        }
        for (String key : new String[]{"widget_text_on_dark", "widget_text_on_light"}) {
            for (String color : new String[]{"#000000", "#FFFFFF", "#Ab12Cd", "auto"}) {
                check(Pack.validValue(key, color), "accepted widget color");
                equal(color, Pack.parse(Pack.encode(Map.of(key, color))).values.get(key), "widget-color round trip");
            }
        }
        equal(Pack.MAGIC, Pack.encode(Map.of("dock_tint", "1.00")), "equivalent numeric values stay compact");
        equal("sysglass", Pack.section("dock_on"), "Dock stays with its settings page");
        equal("sysglass", Pack.section("widget_text_on_dark"), "widget text stays with its settings page");
        equal("sysglass", Pack.section("nc_dark_glass"), "panel dark glass stays with its settings page");
    }

    private static void malformedValues() {
        for (String value : new String[]{"#12345", "#1234567", "#G01234", "bad-color", "#FFFFFF/extra"}) {
            check(!Pack.validValue("widget_text_on_dark", value), "malformed color is rejected");
        }
        for (String value : new String[]{"com.good,,com.also", "com.good,", ",com.good", "com.good/extra",
                "com.good package", "com.1bad", "../private", "com." + "x".repeat(256)}) {
            check(!Pack.validValue("island_noti_pkgs", value), "malformed app list is rejected");
        }
        for (String value : new String[]{"2/invalid", "2=invalid", "1".repeat(33)}) {
            Pack.Parsed p = Pack.parse(Pack.MAGIC + " s2=" + value);
            equal("1", p.values.get("sysglass_tint"), "invalid scalar does not become a truncated valid value");
            equal(1, p.skipped, "invalid scalar is counted");
        }
        Pack.Parsed unknown = Pack.parse(Pack.MAGIC + " z1=1 b999999999999999999999=1 i1=2 b999=1");
        equal(4, unknown.skipped, "unknown indices, overflowing indices and tombstones are skipped");
        equal("3", Pack.parse(Pack.MAGIC + " s2＝2 s2=3").values.get("sysglass_tint"), "duplicate values use the final complete assignment");
    }

    private static void equal(Object expected, Object actual, String message) {
        check(Objects.equals(expected, actual), message + ": expected " + expected + ", got " + actual);
    }

    private static void check(boolean passed, String message) {
        checks++;
        if (!passed) throw new AssertionError(message);
    }
}
