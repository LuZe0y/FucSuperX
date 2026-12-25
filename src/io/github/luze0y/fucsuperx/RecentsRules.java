package io.github.luze0y.fucsuperx;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 从旧多任务模块提取的圆角 / 清除栏匹配条件；同组出现歧义时不安装 Hook。 */
final class RecentsRules {
    static final String ROOT = "com.vivo.recents.";
    static final String CORNER = ROOT + "util.TaskCornerRadius";
    static final String[] BOTTOM = {"SingleRecentsBottomActions", "SingleLayoutModeBottomActions",
            "SeparateRecentsBottomActions", "CombinedRecentsBottomActions"};
    private final Map<String, List<String>> candidates = new LinkedHashMap<>();

    static boolean accepts(String kind, String owner, String name) {
        if (owner == null || name == null || !name.matches("[a-zA-Z_$][a-zA-Z0-9_$]{0,180}")) return false;
        String folder = "corner".equals(kind) ? ROOT + "util."
                : ("bottom1".equals(kind) || "bottom2".equals(kind)) ? ROOT + "actions." : "";
        return !folder.isEmpty() && owner.startsWith(folder)
                && owner.substring(folder.length()).matches("[a-zA-Z_$][a-zA-Z0-9_$]{0,180}");
    }

    void offer(String owner, String name, int flags, String result, List<String> args,
               Set<String> calls, String tags) {
        if (Modifier.isAbstract(flags) || Modifier.isNative(flags) || (flags & 0x1040) != 0) return;
        String kind = null;
        if (Modifier.isStatic(flags) && "float".equals(result)
                && args.equals(Arrays.asList("android.content.Context", "int"))
                && calls.contains("getResources") && calls.contains("getDimension")
                && (calls.contains("getFilletLevel") || calls.contains("getDefaultRadius"))) kind = "corner";
        if (!Modifier.isStatic(flags) && Modifier.isPrivate(flags) && "void".equals(result)
                && (args.size() == 1 || args.size() == 2)
                && Collections.frequency(args, "boolean") == args.size()
                && calls.contains("setVisibility") && calls.contains("setAlpha")
                && (tags.contains("BottomActions") || tags.contains("relayoutBottomActions"))) {
            kind = "bottom" + args.size();
        }
        if (kind == null || !accepts(kind, owner, name)) return;
        String group = "corner".equals(kind) ? kind : "bottom:" + owner;
        candidates.computeIfAbsent(group, k -> new ArrayList<>()).add(kind + "|" + owner + "|" + name);
    }

    List<String> unique() {
        List<String> result = new ArrayList<>();
        for (List<String> group : candidates.values()) if (group.size() == 1) result.add(group.get(0));
        return result;
    }
}
