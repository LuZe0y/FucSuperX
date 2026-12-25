package io.github.luze0y.fucsuperx;

import java.util.HashMap;
import java.util.Map;

/** JVM tests for iOS layout, SIM routing and share codes. */
public final class IosCheck {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        check(SbGlyph.style("5") == IosLayout.STYLE && SbGlyph.style("6") == 1, "style");
        for (int i = 1; i <= 4; i++) check(SbGlyph.style("" + i) == i, "legacy style");
        IosLayout def = IosLayout.DEFAULT;
        check(IosIcons.batteryTextColor(0xff222222) == 0xffffffff, "dark battery: white digits");
        check(IosIcons.batteryTextColor(0xffffffff) == 0xff000000, "light battery: black digits");
        check(IosIcons.batteryTextColor(0x80f0f0f0) == 0xff000000, "ignore opacity for contrast");
        check(def.hasNetwork(SbGlyph.NET_WIFI, true, ""), "airplane + Wi-Fi");
        check(!def.hasNetwork(SbGlyph.NET_CELL, true, "5G"), "airplane");
        check(def.hasNetwork(SbGlyph.NET_CELL, false, "5GA"), "5GA");
        check(!def.hasNetwork(SbGlyph.NET_CELL, false, ""), "unknown RAT");
        check(!def.hasNetwork(SbGlyph.NET_NONE, false, "5G"), "no route");
        IosLayout.Row standard = def.new Row(false, false, false, 56);
        check(def.signal == .9f && def.wifi == .9f && def.rat == .9f && def.battery == .9f, "90% overall default");
        check(Math.abs(standard.width(true) - 64.8f) < .001f
                && Math.abs(standard.width(false) - 44.1f) < .001f, "default geometry");
        // V2425A: the VPN slot ends 11 px before the native container edge at 560 dpi.
        for (int inset : new int[]{0, 7, 11, 15, 21}) {
            float wifiGap = inset - 14 + standard.leadingPadding(true, true, 3.5f, 139, inset, -14, -14);
            check(Math.abs(wifiGap - 16.2f) < .2f, "match visible Wi-Fi gap");
            check(Math.abs(wifiGap - (inset - 14 + standard.leadingPadding(true, true, 3.5f, 124, inset, -14, -14))) < .01f,
                    "lockscreen and top bar match");
            float mobileGap = inset - 14 + standard.leadingPadding(true, false, 3.5f, 139, inset, -14, -14);
            check(Math.abs(mobileGap - 12.44f) < .1f, "cellular slot");
            float manual = inset - 7 + standard.leadingPadding(true, true, 3.5f, 139, inset, -7, -14);
            check(Math.abs(manual - wifiGap - 7) < .01f, "manual gap applied once");
            check(inset - 42 + standard.leadingPadding(false, false, 3.5f, 139, inset, -42, -14) >= 3.5f,
                    "minimum gap with negative margin");
        }
        check(SbDataSim.choose(1, 1, 2) == 2, "new default wins before route handoff");
        check(SbDataSim.choose(2, 2, 1) == 1, "temporary secondary data connection");
        check(SbDataSim.choose(-1, 2, 1) == 1, "VPN or Wi-Fi with temporary active SIM");
        check(SbDataSim.choose(-1, Integer.MAX_VALUE, 1) == 1, "only default available");
        check(SbDataSim.choose(2, 1, -1) == -1, "ambiguous handoff");
        check(SbDataSim.choose(2, -1, -1) == 2, "only cellular route");
        check(SbDataSim.choose(-1, 1, Integer.MAX_VALUE) == 1, "only active SIM");
        check(SbDataSim.choose(-1, -1, -1) == -1, "unknown data SIM");
        check(SbDataSim.compareSlots(1, 2, 0, 7) > 0, "physical order before subscription IDs");
        check(SbDataSim.compareSlots(-1, 1, 1, 2) > 0, "unknown slot last");
        check(SbDataSim.compareSlots(-1, 1, -1, 2) < 0, "stable fallback");
        check(SbDataSim.level(-1) == 0 && SbDataSim.level(3) == 3 && SbDataSim.level(5) == 4, "signal bounds");
        check(!SbDataSim.dual(2, 2) && !SbDataSim.dual(2, Integer.MAX_VALUE), "invalid dual SIM");
        check(SbDataSim.matchingView(1, 2, 1) == 1, "reversed order");
        check(SbDataSim.matchingView(1, 1, 2) == 0, "first SIM");
        check(SbDataSim.matchingView(1, -1, 2) == -1, "no cross-SIM fallback");
        check(SbDataSim.matchingView(2, 2, 2) == -1, "ambiguous views");
        check(SbDataSim.matchingView(2, -1, 2) == -1, "incomplete pair");
        SbDataSim.Display first = new SbDataSim.Display(), second = new SbDataSim.Display();
        first.label = "5GA";
        check(first.visibleLabel().isEmpty(), "wait for service");
        first.inService = true;
        check(first.visibleLabel().equals("5GA"), "display info before service");
        second.inService = true;
        check(second.visibleLabel().isEmpty(), "switch waits for new subscription");
        second.label = "4G";
        first.label = "3G";
        check(second.visibleLabel().equals("4G"), "late update is isolated");
        second.dataEnabled = false;
        check(second.visibleLabel().isEmpty(), "mobile data disabled");
        SbDataSim.Display rebound = new SbDataSim.Display();
        rebound.inService = true;
        check(rebound.visibleLabel().isEmpty(), "A-B-A starts clean");
        check(SbSignalStack.NetworkType.forSimple(true, false, 100, "sys") == SbSignalStack.NetworkType.NATIVE,
                "preserve native simple mode");
        check(SbSignalStack.NetworkType.forSimple(false, true, 110, "lock") == SbSignalStack.NetworkType.NATIVE,
                "leave single, virtual and satellite rows alone");
        check(SbSignalStack.NetworkType.forSimple(true, true, 110, "lock") == SbSignalStack.NetworkType.HIDE,
                "hide type overrides style");
        check(SbSignalStack.NetworkType.forSimple(true, false, 110, "sys") == SbSignalStack.NetworkType.CUSTOM
                && SbSignalStack.NetworkType.forSimple(true, false, 100, "lock") == SbSignalStack.NetworkType.CUSTOM,
                "simple type scale and font");
        check("5GA".equals(SbSignalStack.NetworkType.label("vivo_ic_5g_a_mobiledata_simple"))
                && "4G+".equals(SbSignalStack.NetworkType.label("vivo_ic_4g_plus_mobiledata_simple"))
                && SbSignalStack.NetworkType.label("ic_sat_mobiledata") == null, "simple resources");
        check("5G".equals(SbDataSim.resolveLabel("5G", "4G")), "stale 4G");
        check("4G".equals(SbDataSim.resolveLabel("4G", "5G")), "stale 5G");
        check("5GA".equals(SbDataSim.resolveLabel("5G", "5GA")), "vivo 5GA");
        check("5G".equals(SbDataSim.resolveLabel("5G", null)), "missing drawable");
        check(!def.roaming && def.inlineBolt && def.insidePercent && !def.rightPercent && !def.readouts, "defaults");

        Map<String,String> fields = new HashMap<>();
        String p = IosLayout.PREFIX;
        fields.put(p + "all", "100");
        IosLayout full = new IosLayout(fields::getOrDefault);
        check(full.new Row(false, false, false, 56).width(true) == 72, "explicit 100% preserved");
        fields.clear();
        check(!def.outlineBattery, "keep classic on upgrade");
        fields.put(p + "battery_style", "ios26");
        IosLayout outline = new IosLayout(fields::getOrDefault);
        check(outline.outlineBattery && !outline.insidePercent && !outline.rightPercent, "outline hides digits by default");
        check(outline.new Row(false, false, false, 100).width(true) == standard.width(true), "same anchor");
        fields.put(p + "outline_percent", "1");
        fields.put(p + "percent", "0");
        check(new IosLayout(fields::getOrDefault).insidePercent, "outline digits independent");
        fields.put(p + "battery_style", "classic");
        check(!new IosLayout(fields::getOrDefault).insidePercent, "classic digits preserved");
        for (String style : new String[]{"classic", "ios26"}) {
            fields.put(p + "battery_style", style);
            String key = style.equals("classic") ? "percent" : "outline_percent";
            for (String position : new String[]{"0", "1", "right"}) {
                fields.put(p + key, position);
                for (String bolt : new String[]{"0", "1"}) {
                    fields.put(p + "bolt", bolt);
                    IosLayout charge = new IosLayout(fields::getOrDefault);
                    check(!charge.largeBolt(false), "no bolt while discharging");
                    check(charge.largeBolt(true) == ("1".equals(bolt) && !"1".equals(position)),
                            "large bolt " + style + " " + position + " " + bolt);
                }
            }
            fields.put(p + key, "right");
            fields.put(p + "bolt", "0");
            IosLayout right = new IosLayout(fields::getOrDefault);
            check(right.rightPercent && !right.insidePercent, "right only");
            for (int level : new int[]{-1, 0, 9, 10, 99, 100, 101}) {
                IosLayout.Row row = right.new Row(false, true, false, level);
                IosLayout.Row tight = right.new Row(false, true, true, level);
                int digits = Integer.toString(Math.max(0, Math.min(100, level))).length();
                check(row.digitsWidth == digits * 8 && row.digitsWidth == tight.digitsWidth, "number of digits");
                check(row.batteryWidth == (34 + 2 + row.digitsWidth) * right.battery, "bolt + right digits");
                check(Math.abs(tight.batteryWidth + right.battery - row.batteryWidth) < .001f, "tight gap");
            }
            String packKey = "sb_capsule_ios_" + key;
            check("right".equals(Pack.parse(Pack.encode(Map.of(packKey, "right"))).values.get(packKey)), "share " + style);
        }
        fields.put(p + "battery_style", "unknown");
        check(!new IosLayout(fields::getOrDefault).outlineBattery, "unknown style fallback");
        fields.clear();
        String[] sizes = {"all", "signal", "wifi", "rat", "battery"};
        String[] gaps = {"signal_wifi", "wifi_battery", "signal_rat", "rat_battery"};
        int cases = 0;
        for (int mask = 0; mask < 16384; mask++) {
            for (int i = 0; i < sizes.length; i++) fields.put(p + sizes[i], (mask & (1 << i)) == 0 ? "70" : "130");
            for (int i = 0; i < gaps.length; i++) fields.put(p + gaps[i], (mask & (32 << i)) == 0 ? "-3" : "10");
            fields.put(p + "type", (mask & 512) == 0 ? "0" : "1");
            fields.put(p + "bolt", (mask & 1024) == 0 ? "0" : "1");
            fields.put(p + "roaming", (mask & 2048) == 0 ? "0" : "1");
            fields.put(p + "inset", (mask & 4096) == 0 ? "0" : "20");
            fields.put(p + "percent", (mask & 8192) == 0 ? "1" : "right");
            IosLayout l = new IosLayout(fields::getOrDefault);
            IosLayout.Row plain = l.new Row(false, false, false, 100);
            check(!plain.showR && !plain.outsideBolt, "no phantom marks");
            for (int state = 0; state < 4; state++) {
                boolean roam = (state & 1) != 0, charge = (state & 2) != 0;
                IosLayout.Row wide = l.new Row(roam, charge, false, 100);
                IosLayout.Row tight = l.new Row(roam, charge, true, 100);
                check(wide.width(true) >= tight.width(true) && tight.width(true) > tight.width(false), "tier widths");
                for (IosLayout.Row row : new IosLayout.Row[]{wide, tight}) {
                    float startGap = 11 - 14 + row.leadingPadding(true, true, 3.5f, 36, 11, -14, -14);
                    check(startGap >= 3.49f && startGap <= 21.01f, "bounded system icon gap");
                    check(row.wifiStart >= .99f && row.wifiStart + 17 * l.wifi <= row.slot - .99f, "Wi-Fi clearance");
                    check(!l.showType || row.ratStart >= .99f && row.ratStart + IosLayout.RAT_WIDTH * l.rat <= row.slot - .99f, "RAT clearance");
                    check(row.showR == (l.roaming && roam) && row.outsideBolt == (!l.inlineBolt && charge), "optional marks");
                    check(row.pixelScale(true, 3.5f, 36) * row.height(true) <= 36.01f, "short bar");
                }
            }
            check(l.showType == l.hasNetwork(SbGlyph.NET_CELL, false, "4G"), "type switch");
            cases++;
        }
        fields.clear();
        fields.put(p + "all", "120");
        fields.put(p + "signal", "110");
        fields.put(p + "rat", "90");
        fields.put(p + "wifi", "NaN");
        fields.put(p + "battery", "5000");
        IosLayout scaled = new IosLayout(fields::getOrDefault);
        check(Math.abs(scaled.signal - 1.32) < .001 && Math.abs(scaled.rat - 1.08) < .001, "nested scaling");
        check(Math.abs(scaled.wifi - 1.2) < .001 && Math.abs(scaled.battery - 1.56) < .001, "finite and bounded");
        Pack.Parsed old = Pack.parse("咕嘎 b18=4 b34=115");
        check(old.values.get("sb_capsule_style").equals("4") && old.values.get("sb_capsule_zone_upper_size").equals("115"), "old IDs");
        for (String size : sizes) {
            check(old.values.get("sb_capsule_ios_" + size).equals(Integer.toString(IosLayout.defaultScale(size))),
                    "pack and slider defaults match: " + size);
        }
        check(Pack.encode(Map.of("sb_capsule_ios_all", "90")).equals(Pack.MAGIC), "omit default size");
        check(Pack.encode(Map.of("sb_capsule_ios_all", "100")).equals("咕嘎 b35=100"), "share explicit 100%");
        check("classic".equals(old.values.get("sb_capsule_ios_battery_style")), "old battery style");
        check(Pack.encode(Map.of("sb_capsule_ios_battery_style", "ios26", "sb_capsule_ios_outline_percent", "1"))
                .equals("咕嘎 b58=ios26 b59=1"), "new battery IDs");
        int count = 0;
        for (var item : Pack.parse(Pack.MAGIC).values.entrySet()) {
            String key = item.getKey();
            String value = Pack.allowsEmpty(key) ? "com.example.test"
                    : key.startsWith("widget_text_") ? "#123456"
                    : item.getValue().equals("100") || item.getValue().equals("90") ? "110"
                    : item.getValue().equals("1") ? "0" : "1";
            Pack.Parsed roundTrip = Pack.parse(Pack.encode(Map.of(key, value)));
            check(roundTrip.changed == 1 && value.equals(roundTrip.values.get(key)), key);
            count++;
        }
        check(Pack.encode(Map.of("sb_capsule_style","5")).equals("咕嘎 b18=5"), "style id");
        System.out.println(cases + " layouts x 8 states, " + count + " pack keys, SIM routing and network policy passed");
    }
}
