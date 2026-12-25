package io.github.luze0y.fucsuperx;

import java.util.HashSet;
import java.util.Set;

/** Deterministic JVM tests; all elapsed times are simulated without sleeping. */
public final class SettingsStatusBarTest {
    private static int checks;

    public static void main(String[] args) {
        timing();
        offsets();
        colors();
        System.out.println("PASS: " + checks + " settings status-bar policy assertions");
    }

    private static void timing() {
        long timeout = SettingsStatusBarPolicy.IDLE_HIDE_MS;
        equal(60_000L, timeout, "idle hide deadline");
        for (long last : new long[]{0, 1, 100_000, 1_000_000_000_000L}) {
            check(!hide(last, last, true, true, false), "visible after interaction");
            check(!hide(last + timeout - 1, last, true, true, false), "visible before deadline");
            check(hide(last + timeout, last, true, true, false), "hidden at deadline");
            check(hide(last + timeout + 1, last, true, true, false), "hidden after deadline");
            check(!hide(last + timeout, last, false, true, false), "paused window excluded");
            check(!hide(last + timeout, last, true, false, false), "unfocused window excluded");
            check(!hide(last + timeout, last, true, true, true), "modal/IME/touch/accessibility excluded");
            check(!hide(last + timeout, last + timeout, true, true, false), "interaction restores full timeout");
        }
        check(!hide(100, 101, true, true, false), "clock reversal cannot trigger hiding");
        check(hide(Long.MAX_VALUE, 0, true, true, false), "long uptime does not overflow");
    }

    private static boolean hide(long now, long last, boolean resumed, boolean focused, boolean blocked) {
        return SettingsStatusBarPolicy.shouldHide(now, last, resumed, focused, blocked);
    }

    private static void offsets() {
        long interval = SettingsStatusBarPolicy.SHIFT_INTERVAL_MS;
        check(interval >= 30_000 && interval <= 60_000, "shift interval is within requested range");
        equal(0, SettingsStatusBarPolicy.offsetX(0), "initial horizontal position");
        equal(0, SettingsStatusBarPolicy.offsetY(0), "initial vertical position");
        equal(0, SettingsStatusBarPolicy.offsetX(interval - 1), "no premature shift");
        equal(1, SettingsStatusBarPolicy.offsetX(interval), "one physical pixel at 45 seconds");
        Set<String> positions = new HashSet<>();
        for (int i = 0; i < 1_000; i++) {
            long elapsed = i * interval;
            int x = SettingsStatusBarPolicy.offsetX(elapsed), y = SettingsStatusBarPolicy.offsetY(elapsed);
            check(Math.abs(x) <= 1 && Math.abs(y) <= 1, "bounded physical-pixel offsets");
            equal(x, SettingsStatusBarPolicy.offsetX(elapsed + interval - 1), "stable x within interval");
            equal(y, SettingsStatusBarPolicy.offsetY(elapsed + interval - 1), "stable y within interval");
            positions.add(x + "," + y);
        }
        equal(9, positions.size(), "nine distinct positions in repeatable cycle");
        for (long elapsed : new long[]{-1, Long.MIN_VALUE, Long.MAX_VALUE}) {
            check(Math.abs(SettingsStatusBarPolicy.offsetX(elapsed)) <= 1, "extreme elapsed x");
            check(Math.abs(SettingsStatusBarPolicy.offsetY(elapsed)) <= 1, "extreme elapsed y");
        }
    }

    private static void colors() {
        check(SettingsStatusBarPolicy.preferDarkIcons(0xFFFFFFFF), "white background uses dark icons");
        check(!SettingsStatusBarPolicy.preferDarkIcons(0xFF000000), "black background uses light icons");
        Set<Integer> darkColors = new HashSet<>(), lightColors = new HashSet<>();
        for (boolean dark : new boolean[]{false, true}) {
            for (int y : new int[]{Integer.MIN_VALUE, -1, 0, 160, 320, 640, Integer.MAX_VALUE}) {
                for (int phase = 0; phase < 9; phase++) {
                    int color = SettingsStatusBarPolicy.background(dark, y,
                            phase * SettingsStatusBarPolicy.SHIFT_INTERVAL_MS);
                    check((color >>> 24) == 255, "background is reliably opaque over glass");
                    check(color != 0xFF000000 && color != 0xFFFFFFFF, "no pure black or white status strip");
                    boolean darkIcons = SettingsStatusBarPolicy.preferDarkIcons(color);
                    check(darkIcons != dark, "icon polarity follows background contrast");
                    int icon = darkIcons ? 0xFF000000 : 0xFFFFFFFF;
                    check(SettingsStatusBarPolicy.contrast(color, icon) >= 4.5, "readable system-icon contrast");
                    check(SettingsStatusBarPolicy.contrast(color, dark ? 0xFF000000 : 0xFFF3F3F5) < 1.6,
                            "status strip stays close to page luminance");
                    (dark ? darkColors : lightColors).add(color);
                }
            }
            int initial = SettingsStatusBarPolicy.background(dark, 0, 0);
            equal(initial, SettingsStatusBarPolicy.background(dark, -1, -1), "negative input clamps safely");
            check(initial != SettingsStatusBarPolicy.background(dark, 640, 0), "background responds to scrolling");
            check(initial != SettingsStatusBarPolicy.background(dark, 0,
                    SettingsStatusBarPolicy.SHIFT_INTERVAL_MS), "background varies with time");
        }
        check(darkColors.size() > 2 && lightColors.size() > 2, "both themes have subtle color variation");
    }

    private static void equal(long expected, long actual, String message) {
        check(expected == actual, message + ": expected " + expected + ", got " + actual);
    }

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
}
