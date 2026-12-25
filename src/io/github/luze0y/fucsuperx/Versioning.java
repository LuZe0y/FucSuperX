package io.github.luze0y.fucsuperx;

/** 版本比较工具：只读取连续数字版本段，不把发行标记当作数值。 */
final class Versioning {
    private Versioning() {
    }

    static int compare(String a, String b) {
        String sa = base(a), sb = base(b);
        String[] x = sa.split("\\."), y = sb.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = part(i < x.length ? x[i] : "");
            long q = part(i < y.length ? y[i] : "");
            if (p != q) return Long.compare(p, q);
        }
        return 0;
    }

    /** 提取开头连续的数字版本，例如 v4.3.2-preview.1 -> 4.3.2。 */
    static String base(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (!value.isEmpty() && (value.charAt(0) == 'v' || value.charAt(0) == 'V')) {
            value = value.substring(1);
        }
        int end = 0;
        boolean digit = false;
        while (end < value.length()) {
            char c = value.charAt(end);
            if (c >= '0' && c <= '9') {
                digit = true;
                end++;
            } else if (c == '.' && end + 1 < value.length()
                    && value.charAt(end + 1) >= '0' && value.charAt(end + 1) <= '9') {
                end++;
            } else {
                break;
            }
        }
        return digit ? value.substring(0, end) : "";
    }

    private static long part(String value) {
        if (value == null || value.isEmpty()) return 0;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
