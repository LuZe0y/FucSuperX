package io.github.luze0y.fucsuperx;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.github.luze0y.fucsuperx.SettingsActivity.Prop;

/** Exercises compiled production Prop and Conf using host-only preferences and a virtual clock. */
public final class PreferencesIntegrationTest {
    private static int checks;
    private static final String PREFIX = "persist.land.";
    private static final MemoryPreferences PREFS = new MemoryPreferences();
    private static final List<String> EVENTS = new ArrayList<>();
    private static final Map<String, String> DEFAULTS = Pack.parse(Pack.MAGIC).values;
    private static final Map<String, String> SAMPLES = PackSharingTest.samples();
    private static final Map<String, String> LOCAL = Map.of(
            "recents_hide_clear", "0", "recents_corner", "0", "recents_corner_radius", "40",
            "sb_capsule_center", "0", "sb_capsule_offset", "7", "ui_lang", "en",
            "island_glass_debug", "1", "settings_entry", "0", "updater_no_autocheck", "1",
            "nc_background_image", "0123456789abcdef0123456789abcdef");

    public static void main(String[] args) throws Exception {
        setPreferences(PREFS);
        Conf.init(group -> {
            equal("config", group, "remote-preferences group");
            return PREFS;
        }, "host-tests");
        Conf.subscribe(EVENTS::add);
        burnInPreferences();
        importAndEdit();
        groupSwitches();
        defaultRestoration();
        emptyListsAndLegacyPacks();
        notificationDelivery();
        unavailableServiceAndCommitFailure();
        System.out.println("PASS: " + checks + " preference integration assertions (compiled Prop/Conf, host fakes)");
    }

    private static void burnInPreferences() throws Exception {
        reset(DEFAULTS);
        check(Prop.set(SbBurnIn.PROP_ON, "1"), "independent burn-in toggle");
        check(Prop.set(SbBurnIn.PROP_MODE, SbBurnIn.CUSTOM), "select custom burn-in scope");
        check(Prop.setRaw(SbBurnIn.PROP_PKGS, "example.one,example.two"), "save burn-in apps");
        equal(List.of("sb_burn_in", "sb_burn_in_mode", "sb_burn_in_pkgs"), EVENTS,
                "burn-in preferences notify immediately and independently");
        check(Prop.writePack(SAMPLES, List.of(Pack.SECTIONS)), "enable a shared status bar configuration");
        for (String capsule : List.of("0", "1")) {
            check(Prop.set(PREFIX + "sb_capsule", capsule), "change custom status bar independently");
            for (String enabled : List.of("0", "1")) {
                check(Prop.set(SbBurnIn.PROP_ON, enabled), "set burn-in independently");
                effective("sb_capsule", capsule);
                effective("sb_burn_in", enabled);
                effective("sb_burn_in_mode", SbBurnIn.CUSTOM);
                effective("sb_burn_in_pkgs", "example.one,example.two");
            }
        }
        check(Prop.setRaw(SbBurnIn.PROP_PKGS, ""), "clear the final selection");
        equal("", Conf.get(SbBurnIn.PROP_PKGS, ""), "empty list reaches SystemUI");
        check(!PREFS.contains(Pack.PK + "sb_burn_in_pkgs"), "no package names in the shared group");
    }

    private static void importAndEdit() throws Exception {
        for (int order = 0; order < 3; order++) {
            reset(DEFAULTS);
            PREFS.notificationOrder = order;
            Pack.Parsed imported = Pack.parse(Pack.encode(SAMPLES));
            check(Prop.writePack(imported.values, imported.sections()), "import succeeds for callback order " + order);
            Handler.advanceBy(121);
            for (String key : DEFAULTS.keySet()) {
                effective(key, SAMPLES.get(key));
                equal(DEFAULTS.get(key), PREFS.getString(key, null), "import preserves personal value: " + key);
                check(Prop.has(PREFIX + Pack.PK + key), "import stores every parameter, including app lists");
            }
            expectAllGroupNotifications();
            localUnchanged();
        }
        reset(DEFAULTS);
        check(Prop.writePack(DEFAULTS, List.of(Pack.SECTIONS)), "load defaults for editing");
        for (Map.Entry<String, String> value : SAMPLES.entrySet()) {
            String key = value.getKey();
            boolean saved = Pack.allowsEmpty(key) ? Prop.setRaw(PREFIX + key, value.getValue())
                    : Prop.set(PREFIX + key, value.getValue());
            check(saved, "parameter editor accepts shareable value: " + key);
            effective(key, value.getValue());
            equal(DEFAULTS.get(key), PREFS.getString(key, null), "editing the pack preserves personal parameter: " + key);
        }
        Handler.advanceBy(121);
        expectAllGroupNotifications();
        equal(SAMPLES, Pack.parse(Pack.encode(effectiveValues())).values, "edited pack can be backed up and reloaded");
        check(!Prop.set(PREFIX + "widget_text_on_dark", "invalid"), "invalid widget color cannot be stored");
        check(!Prop.setRaw(PREFIX + "island_noti_pkgs", "com.example/invalid"), "invalid app list cannot be stored");
        localUnchanged();
    }

    private static void groupSwitches() throws Exception {
        reset(DEFAULTS);
        check(Prop.writePack(SAMPLES, List.of(Pack.SECTIONS)), "load shared values");
        Handler.advanceBy(121);
        for (String section : Pack.SECTIONS) {
            freshNotifications();
            check(Prop.stopUsing(section, null), "disable parameter group");
            Handler.advanceBy(121);
            expectGroupNotifications(section);
            for (String key : DEFAULTS.keySet()) {
                effective(key, section.equals(Pack.section(key)) ? DEFAULTS.get(key) : SAMPLES.get(key));
            }
            freshNotifications();
            check(Prop.setUsing(section), "re-enable parameter group");
            Handler.advanceBy(121);
            expectGroupNotifications(section);
            for (String key : SAMPLES.keySet()) effective(key, SAMPLES.get(key));
        }
        localUnchanged();
    }

    private static void defaultRestoration() throws Exception {
        reset(SAMPLES);
        check(Prop.writePack(SAMPLES, List.of(Pack.SECTIONS)), "load pack for default restoration");
        for (String section : Pack.SECTIONS) {
            freshNotifications();
            check(Prop.stopUsing(section, DEFAULTS), "restore a default backup when disabling a group");
            Handler.advanceBy(121);
            expectGroupNotifications(section);
            for (String key : DEFAULTS.keySet()) {
                if (section.equals(Pack.section(key))) {
                    effective(key, DEFAULTS.get(key));
                    equal(DEFAULTS.get(key), PREFS.getString(key, null), "default backup becomes personal value");
                }
            }
        }
        localUnchanged();

        reset(SAMPLES);
        check(Prop.writePack(DEFAULTS, List.of(Pack.SECTIONS)), "load pack before clearing");
        check(Prop.stopUsing("sb", null), "leave status bar on personal parameters");
        freshNotifications();
        check(Prop.clearPack(DEFAULTS), "clear pack with a default backup");
        Handler.advanceBy(121);
        for (String key : DEFAULTS.keySet()) {
            effective(key, "sb".equals(Pack.section(key)) ? SAMPLES.get(key) : DEFAULTS.get(key));
            check(!PREFS.contains(Pack.PK + key), "clear removes every shared parameter");
        }
        for (String section : Pack.SECTIONS) check(!Prop.using(section), "clear disables all groups");
        for (String section : new String[]{"island", "sysglass", "nc"}) expectGroupNotifications(section);
        localUnchanged();

        reset(SAMPLES);
        check(Prop.writePack(DEFAULTS, List.of(Pack.SECTIONS)), "load pack without a default backup");
        check(Prop.clearPack(null), "clear without overwriting personal values");
        for (String key : SAMPLES.keySet()) effective(key, SAMPLES.get(key));
        localUnchanged();
    }

    private static void emptyListsAndLegacyPacks() throws Exception {
        Map<String, String> personal = new LinkedHashMap<>(DEFAULTS);
        personal.put("island_noti_pkgs", "com.example.personal");
        personal.put("island_wl_pkgs", "com.example.personal");
        reset(personal);
        check(Prop.writePack(DEFAULTS, List.of(Pack.SECTIONS)), "load explicit empty app lists");
        for (String key : new String[]{"island_noti_pkgs", "island_wl_pkgs"}) {
            effective(key, "");
            check(Prop.has(PREFIX + Pack.PK + key), "empty app lists still count as loaded parameters");
            check(Prop.setRaw(PREFIX + key, "com.example.changed"), "app-picker edits target the active pack");
            effective(key, "com.example.changed");
            equal("com.example.personal", PREFS.getString(key, null), "app-picker edits preserve personal selections");
            check(Prop.setRaw(PREFIX + key, ""), "app-picker can deselect every application");
            effective(key, "");
        }
        check(Prop.stopUsing("island", null), "disable empty-list pack");
        effective("island_noti_pkgs", "com.example.personal");
        check(Prop.setUsing("island"), "re-enable empty-list pack");
        effective("island_noti_pkgs", "");
        PREFS.edit().remove("pk_island_noti_pkgs").apply();
        effective("island_noti_pkgs", "com.example.personal");
        PREFS.edit().remove("pk_dock_on").putString("dock_on", "1").apply();
        effective("dock_on", "1");
        localUnchanged();
    }

    private static void notificationDelivery() throws Exception {
        reset(DEFAULTS);
        PREFS.emit("pack_name");
        PREFS.emit("copy_unknown");
        PREFS.emit("pk_recents_corner");
        PREFS.emit(null);
        check(EVENTS.isEmpty(), "metadata, unknown groups and local pack keys do not trigger modules");
        PREFS.emit("recents_corner");
        equal(List.of("recents_corner"), EVENTS, "local parameters still notify immediately");
        freshNotifications();
        PREFS.emit("pk_dock_tint");
        PREFS.emit("pk_widget_text_on_dark");
        PREFS.emit("pk_panel_dark_glass_depth");
        equal(List.of("dock_tint"), EVENTS, "only the first change in a batch is immediate");
        equal(1, Handler.pendingTasks(), "a group batch schedules one trailing refresh");
        Handler.advanceBy(119);
        equal(1, EVENTS.size(), "trailing refresh waits until the group window ends");
        Handler.advanceBy(1);
        expectGroupNotifications("sysglass");
        equal(1 + Pack.triggers("sysglass").size(), EVENTS.size(), "trailing refresh reaches all group domains once");
        equal(0, Handler.pendingTasks(), "batch refresh has completed");

        freshNotifications();
        PREFS.emit("copy_island");
        expectGroupNotifications("island");
        equal(Pack.triggers("island").size(), EVENTS.size(), "an isolated group switch reaches all domains immediately");

        freshNotifications();
        Looper.setMainAvailable(false);
        PREFS.emit("dock_tint");
        PREFS.emit("widget_text_on_light");
        expectGroupNotifications("sysglass");
        equal(0, Handler.pendingTasks(), "missing main looper still refreshes every group domain");
        Looper.setMainAvailable(true);

        List<String> afterFailure = new ArrayList<>();
        Conf.subscribe(key -> { throw new IllegalStateException("test subscriber failure"); });
        Conf.subscribe(afterFailure::add);
        PREFS.emit("settings_entry");
        equal(List.of("settings_entry"), afterFailure, "one failing subscriber does not block later subscribers");
    }

    private static void unavailableServiceAndCommitFailure() throws Exception {
        reset(DEFAULTS);
        PREFS.failNextCommit = true;
        check(!Prop.writePack(SAMPLES, List.of(Pack.SECTIONS)), "failed import is reported");
        for (String key : DEFAULTS.keySet()) {
            effective(key, DEFAULTS.get(key));
            check(!PREFS.contains(Pack.PK + key), "failed commit does not claim stored parameters");
        }
        PREFS.commitSupported = false;
        check(Prop.writePack(SAMPLES, List.of(Pack.SECTIONS)), "apply-only remote service can import a pack");
        for (String key : SAMPLES.keySet()) effective(key, SAMPLES.get(key));
        check(Prop.setRaw(PREFIX + "island_noti_pkgs", ""), "apply-only service can save an empty app selection");
        effective("island_noti_pkgs", "");
        setPreferences(null);
        check(!Prop.writePack(SAMPLES, List.of(Pack.SECTIONS)), "disconnected service cannot import");
        check(!Prop.set(PREFIX + "dock_on", "1"), "disconnected service cannot edit");
        equal("fallback", Prop.get(PREFIX + "dock_tint", "fallback"), "disconnected UI uses its default");
        setPreferences(PREFS);
        localUnchanged();
    }

    private static void reset(Map<String, String> personal) throws Exception {
        Map<String, String> initial = new LinkedHashMap<>(personal);
        initial.putAll(LOCAL);
        PREFS.seed(initial);
        freshNotifications();
    }

    private static void freshNotifications() throws Exception {
        Handler.clearTasks();
        SystemClock.setUptimeMillis(SystemClock.uptimeMillis() + 1000);
        Looper.setMainAvailable(true);
        for (String name : new String[]{"LAST", "PENDING"}) {
            Field field = Conf.class.getDeclaredField(name);
            field.setAccessible(true);
            Object value = field.get(null);
            if (value instanceof Map<?, ?> map) map.clear();
            if (value instanceof java.util.Set<?> set) set.clear();
        }
        Field main = Conf.class.getDeclaredField("main");
        main.setAccessible(true);
        main.set(null, null);
        EVENTS.clear();
    }

    private static void setPreferences(MemoryPreferences preferences) throws Exception {
        Field field = Prop.class.getDeclaredField("prefs");
        field.setAccessible(true);
        field.set(null, preferences);
    }

    private static Map<String, String> effectiveValues() {
        Map<String, String> values = new LinkedHashMap<>();
        for (Map.Entry<String, String> item : DEFAULTS.entrySet()) {
            values.put(item.getKey(), Prop.get(PREFIX + item.getKey(), item.getValue()));
        }
        return values;
    }

    private static void effective(String key, String expected) {
        // Empty personal lists have an empty default in production. Preserve that read contract here.
        String fallback = Pack.allowsEmpty(key) ? "" : "missing";
        equal(expected, Prop.get(PREFIX + key, fallback), "UI effective value: " + key);
        equal(expected, Conf.get(PREFIX + key, fallback), "host-process effective value: " + key);
    }

    private static void expectAllGroupNotifications() {
        for (String section : Pack.SECTIONS) expectGroupNotifications(section);
    }

    private static void expectGroupNotifications(String section) {
        check(new HashSet<>(EVENTS).containsAll(Pack.triggers(section)), "all configuration domains notified: " + section);
    }

    private static void localUnchanged() {
        for (Map.Entry<String, String> value : LOCAL.entrySet()) {
            effective(value.getKey(), value.getValue());
            equal(value.getValue(), PREFS.getString(value.getKey(), null), "local parameter remains unchanged");
            check(!PREFS.contains(Pack.PK + value.getKey()), "local parameter never enters a pack");
        }
    }

    private static void equal(Object expected, Object actual, String message) {
        check(Objects.equals(expected, actual), message + ": expected " + expected + ", got " + actual);
    }

    private static void check(boolean passed, String message) {
        checks++;
        if (!passed) throw new AssertionError(message);
    }
}
