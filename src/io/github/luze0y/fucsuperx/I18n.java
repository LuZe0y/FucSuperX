package io.github.luze0y.fucsuperx;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 轻量多语言支持：默认跟随系统，中文环境用简体中文（zh），其他环境用 English（en）。
 * 译文按需延迟加载；简体中文模式下直接返回原文，不加载译文表。
 */
final class I18n {
    static final String PROP_LANG = "persist.land.ui_lang";
    static final String LANG_AUTO = "";
    static final String LANG_ZH = "zh";
    static final String LANG_EN = "en";
    static final int ZH = 0, EN = 1;

    private static volatile String override = LANG_AUTO;

    private I18n() {
    }

    static void setOverride(String code) {
        if (code == null) {
            override = LANG_AUTO;
            return;
        }
        String norm = code.trim().toLowerCase(Locale.ROOT);
        if (LANG_ZH.equals(norm)) override = LANG_ZH;
        else if (LANG_EN.equals(norm)) override = LANG_EN;
        else override = LANG_AUTO;
    }

    static String getOverride() {
        return override;
    }

    static int lang() {
        String o = override;
        if (!o.isEmpty()) return LANG_ZH.equals(o) ? ZH : EN;
        Locale def = Locale.getDefault();
        String l = def == null ? "" : def.getLanguage();
        return LANG_ZH.equalsIgnoreCase(l) ? ZH : EN;
    }

    static Locale locale() {
        return lang() == ZH ? Locale.SIMPLIFIED_CHINESE : Locale.ENGLISH;
    }

    static String t(String zh) {
        if (zh == null) return "";
        if (lang() == ZH) return zh;
        String en = Holder.MAP.get(zh);
        return en == null || en.isEmpty() ? zh : en;
    }

    static String f(String zhFmt, Object... args) {
        if (zhFmt == null) return "";
        String fmt = t(zhFmt);
        if (lang() == EN && args != null && args.length == 1 && Integer.valueOf(1).equals(args[0])) {
            fmt = I18nMain.singular(zhFmt, fmt);
        }
        try {
            return String.format(locale(), fmt, args);
        } catch (RuntimeException e) {
            try {
                return String.format(Locale.ROOT, zhFmt, args);
            } catch (RuntimeException ignored) {
                return fmt;
            }
        }
    }

    private static final class Holder {
        static final Map<String, String> MAP = build();

        private static Map<String, String> build() {
            Map<String, String> map = new HashMap<>(256);
            I18nMain.register(map);
            I18nSub.register(map);
            return map;
        }
    }
}
