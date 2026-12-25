package io.github.luze0y.fucsuperx;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Convert only fields with a well-defined OriginOS equivalent. Never forward arbitrary keys. */
final class IosPreset {
    static final int LIMIT = 16384;
    final Map<String, String> changes = new LinkedHashMap<>();
    int skipped;

    private IosPreset() {}

    static IosPreset parse(String input) throws JSONException {
        if (input == null || input.length() > LIMIT || input.getBytes(StandardCharsets.UTF_8).length > LIMIT)
            throw new JSONException("size");
        JSONObject root = new JSONObject(input);
        if (!(root.get("schema") instanceof Integer schema) || schema < 1 || schema > 2
                || (schema == 2) != root.has("settings")) throw new JSONException("schema");
        IosPreset preset = new IosPreset();
        JSONObject values = root.getJSONObject("values");
        for (Iterator<String> it = values.keys(); it.hasNext();) {
            String key = it.next();
            Object value = values.get(key);
            String suffix = key.toLowerCase(Locale.ROOT);
            switch (key) {
                case "ALL", "SIGNAL", "WIFI", "RAT", "BATTERY" ->
                        preset.number(suffix, value, 70, 130, false);
                case "SIGNAL_WIFI", "WIFI_BATTERY", "SIGNAL_RAT", "RAT_BATTERY" ->
                        preset.number(suffix, value, -30, 100, true);
                case "SIZE" -> preset.number("clock_size", value, 0, 300, true);
                case "WEIGHT" -> preset.number("clock_weight", value, 0, 900, false);
                default -> preset.skipped++;
            }
        }
        if (schema == 2) {
            JSONObject settings = root.getJSONObject("settings");
            for (Iterator<String> it = settings.keys(); it.hasNext();) {
                String key = it.next();
                Object value = settings.get(key);
                switch (key) {
                    case "large", "inside" -> {
                        if (!(value instanceof Boolean flag)) throw new JSONException(key);
                        preset.changes.put(IosLayout.PREFIX + ("large".equals(key) ? "type" : "bolt"), flag ? "1" : "0");
                    }
                    default -> preset.skipped++;
                }
            }
        }
        if (preset.changes.isEmpty()) throw new JSONException("no compatible fields");
        return preset;
    }

    private void number(String key, Object raw, int min, int max, boolean tenths) throws JSONException {
        if (!(raw instanceof Integer n) || n < min || n > max) throw new JSONException(key);
        changes.put(IosLayout.PREFIX + key, tenths ? Float.toString(n / 10f) : n.toString());
    }
}
