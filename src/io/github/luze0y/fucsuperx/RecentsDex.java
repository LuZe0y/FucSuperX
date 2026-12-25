package io.github.luze0y.fucsuperx;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.util.Log;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

import io.github.libxposed.api.XposedModule;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

/** 固定入口缺失时，在多任务插件 APK 内按调用特征匹配；缓存保存在桌面自己的目录。 */
final class RecentsDex {
    private RecentsDex() {
    }

    static List<Method> resolve(XposedModule module, ClassLoader loader,
                                ApplicationInfo plugin, ApplicationInfo host) {
        List<Method> result = new ArrayList<>();
        if (plugin == null || !"com.vivo.recents".equals(plugin.packageName)) return result;
        File cache = DexKitSupport.cacheFile(host, "fucsuperx_rui_recents.properties");
        String key = DexKitSupport.apkKey(plugin, 1);
        Properties saved = DexKitSupport.readCache(cache);
        if (key.equals(saved.getProperty("key"))) {
            boolean valid = true;
            for (String row : saved.getProperty("rows", "").split("\n")) {
                if (row.isEmpty()) continue;
                Method method = resolveRow(loader, row);
                if (method == null) valid = false;
                else result.add(method);
            }
            if (valid) return result;
            result.clear();
        }
        try (DexKitBridge bridge = DexKitSupport.open(module, plugin)) {
            RecentsRules rules = new RecentsRules();
            inspect(bridge, rules, RecentsRules.ROOT + "util", MethodMatcher.create()
                    .returnType("float").paramTypes("android.content.Context", "int"));
            inspect(bridge, rules, RecentsRules.ROOT + "actions", MethodMatcher.create()
                    .returnType("void").paramTypes("boolean"));
            inspect(bridge, rules, RecentsRules.ROOT + "actions", MethodMatcher.create()
                    .returnType("void").paramTypes("boolean", "boolean"));
            List<String> rows = rules.unique();
            for (String row : rows) {
                Method method = resolveRow(loader, row);
                if (method != null) result.add(method);
            }
            if (result.size() == rows.size()) {
                Properties out = new Properties();
                out.setProperty("key", key);
                out.setProperty("rows", String.join("\n", rows));
                DexKitSupport.writeCache(cache, out);
            }
        } catch (Throwable t) {
            Log.w("FucSuperX", "recents dexkit fallback unavailable: " + t);
        }
        return result;
    }

    private static void inspect(DexKitBridge bridge, RecentsRules rules, String folder, MethodMatcher matcher) {
        for (MethodData method : bridge.findMethod(FindMethod.create().searchPackages(folder).matcher(matcher))) {
            Set<String> calls = new HashSet<>();
            for (MethodData call : method.getInvokes()) calls.add(call.getMethodName());
            StringBuilder tags = new StringBuilder();
            if (calls.contains("setAlpha") && calls.contains("setVisibility")) {
                for (MethodData other : method.getDeclaredClass().getMethods()) {
                    for (String text : other.getUsingStrings()) if (text.contains("BottomActions")) tags.append(text);
                }
            }
            rules.offer(method.getClassName(), method.getMethodName(), method.getModifiers(),
                    method.getReturnTypeName(), method.getParamTypeNames(), calls, tags.toString());
        }
    }

    private static Method resolveRow(ClassLoader loader, String row) {
        try {
            String[] parts = row.split("\\|", -1);
            if (parts.length != 3 || !RecentsRules.accepts(parts[0], parts[1], parts[2])) return null;
            Class<?> owner = Class.forName(parts[1], false, loader);
            if (owner.getClassLoader() != loader) return null;
            Method method;
            if ("corner".equals(parts[0])) {
                method = owner.getDeclaredMethod(parts[2], Context.class, int.class);
                if (!isCorner(method)) return null;
            } else {
                method = "bottom1".equals(parts[0]) ? owner.getDeclaredMethod(parts[2], boolean.class)
                        : owner.getDeclaredMethod(parts[2], boolean.class, boolean.class);
                if (!isBottom(method)) return null;
            }
            method.setAccessible(true);
            return method;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isCorner(Method method) {
        return method != null && method.getReturnType() == float.class
                && Modifier.isStatic(method.getModifiers())
                && java.util.Arrays.equals(method.getParameterTypes(), new Class<?>[]{Context.class, int.class});
    }

    static boolean isBottom(Method method) {
        if (method == null || method.getReturnType() != void.class || Modifier.isStatic(method.getModifiers())
                || !Modifier.isPrivate(method.getModifiers())
                || (method.getParameterCount() != 1 && method.getParameterCount() != 2)) return false;
        for (Class<?> type : method.getParameterTypes()) if (type != boolean.class) return false;
        return true;
    }
}
