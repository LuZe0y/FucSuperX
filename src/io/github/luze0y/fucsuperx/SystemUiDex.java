package io.github.luze0y.fucsuperx;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.util.Log;
import android.view.View;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedModule;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

/**
 * 系统界面（com.android.systemui）与系统界面组件（com.vivo.systemuiplugin）两个 APK 中
 * 下拉背景模糊 VivoDynamicBlurBg 的 DexKit 解析器：两个 APK 的类包名不同，先按已知类名直连，
 * 类或私有 setter 改名时用 DexKit 按 setter 体内的代理字符串 / 静态调用结构恢复并校验唯一目标，
 * 结果按 QUERY_VER + APK 路径/大小/修改时间缓存到对应 APK 的设备加密目录。
 */
final class SystemUiDex {
    private static final String TAG = "FucSuperX";
    private static final int QUERY_VER = 2;
    private static final String CACHE = "fucsuperx_dexkit_systemui.properties";
    private static final String SYS_PKG = "com.android.systemui";
    private static final String PLUGIN_PKG = "com.vivo.systemuiplugin";
    private static final String SYS_BG =
            "com.vivo.systemui.statusbar.panel.background.VivoDynamicBlurBg";
    private static final String PLUGIN_BG =
            "com.vivo.systemuiplugin.systemui.statusbar.panel.background.VivoDynamicBlurBg";
    // Neither keys nor values retain a target ClassLoader strongly.
    private static final Map<ClassLoader, Map<Boolean, WeakReference<Targets>>> MEMORY =
            new WeakHashMap<>();

    private SystemUiDex() {
    }

    static final class Targets {
        Class<?> bgClass;
        Method blurSet;
        Method scaleSet;

        boolean complete() {
            return bgClass != null && valid(blurSet) && valid(scaleSet)
                    && blurSet.getDeclaringClass().isAssignableFrom(bgClass)
                    && scaleSet.getDeclaringClass().isAssignableFrom(bgClass)
                    && !blurSet.equals(scaleSet);
        }
    }

    static Targets resolve(XposedModule module, ClassLoader cl, ApplicationInfo ai, boolean plugin) {
        synchronized (SystemUiDex.class) {
            Map<Boolean, WeakReference<Targets>> roles = MEMORY.get(cl);
            WeakReference<Targets> ref = roles == null ? null : roles.get(plugin);
            Targets cached = ref == null ? null : ref.get();
            if (cached != null && cached.complete()) return cached;
            Targets t = resolveLocked(module, cl, ai, plugin);
            if (t.complete()) {
                if (roles == null) {
                    roles = new java.util.HashMap<>();
                    MEMORY.put(cl, roles);
                }
                roles.put(plugin, new WeakReference<>(t));
            }
            return t;
        }
    }

    private static Targets resolveLocked(XposedModule module, ClassLoader cl, ApplicationInfo ai, boolean plugin) {
        Targets t = new Targets();
        direct(cl, plugin, t);
        if (t.complete()) return t;
        String role = plugin ? PLUGIN_PKG : SYS_PKG;
        ApplicationInfo info = ai != null && role.equals(ai.packageName) ? ai : packageInfo(role);
        File cache = DexKitSupport.cacheFile(info, CACHE);
        String key = DexKitSupport.apkKey(info, QUERY_VER);
        if (cache != null && !key.isEmpty()) {
            Properties p = DexKitSupport.readCache(cache);
            if (key.equals(p.getProperty("key")) && role.equals(p.getProperty("role"))
                    && !oppositeRole(p.getProperty("cls"), plugin) && loadCache(p, cl, t) && t.complete()) {
                Log.i(TAG, "systemui dexkit cache hit");
                return t;
            }
        }
        DexKitBridge bridge = null;
        try {
            bridge = DexKitSupport.open(module, info);
            Targets resolved = new Targets();
            resolved.bgClass = t.bgClass;
            resolved.blurSet = t.blurSet;
            resolved.scaleSet = t.scaleSet;
            dexkit(bridge, cl, resolved);
            if (resolved.bgClass != null && !oppositeRole(resolved.bgClass.getName(), plugin)) t = resolved;
        } catch (Throwable e) {
            Log.w(TAG, "systemui dexkit unavailable: " + e);
        } finally {
            if (bridge != null) {
                try {
                    bridge.close();
                } catch (Throwable ignored) {
                }
            }
        }
        if (!t.complete()) direct(cl, plugin, t);
        if (t.complete()) {
            Log.i(TAG, "systemui dexkit targets resolved: " + t.bgClass.getName());
            if (cache != null && !key.isEmpty()) {
                Properties out = new Properties();
                saveCache(out, t);
                out.setProperty("key", key);
                out.setProperty("role", role);
                DexKitSupport.writeCache(cache, out);
            }
        }
        return t;
    }

    private static void direct(ClassLoader cl, boolean plugin, Targets t) {
        if (t.bgClass == null) {
            t.bgClass = loadClass(cl, plugin ? PLUGIN_BG : SYS_BG);
        }
        if (t.bgClass == null) return;
        if (!valid(t.blurSet)) {
            Method m = findMethod(t.bgClass, "setBlurRadius", float.class);
            if (valid(m)) t.blurSet = m;
        }
        if (!valid(t.scaleSet)) {
            Method m = findMethod(t.bgClass, "setMaterialScale", float.class);
            if (valid(m)) t.scaleSet = m;
        }
    }

    private static void dexkit(DexKitBridge b, ClassLoader cl, Targets t) {
        List<MethodData> blur = t.blurSet == null
                ? candidates(b, cl, "setMaterialBlurRadius", t.bgClass) : null;
        List<MethodData> scale = t.scaleSet == null
                ? candidates(b, cl, "setMaterialScale", t.bgClass) : null;
        if (t.bgClass == null) {
            String chosen = null;
            int count = 0;
            if (blur != null && scale != null) {
                for (MethodData bm : blur) {
                    String cls = declaringClass(bm);
                    if (cls.isEmpty() || pickFor(scale, cls) == null) continue;
                    chosen = cls;
                    count++;
                }
            }
            if (count != 1) return;
            t.bgClass = loadClass(cl, chosen);
            if (t.bgClass == null) return;
        }
        String clsName = t.bgClass.getName();
        if (t.blurSet == null) {
            Method m = method(pickFor(blur, clsName), cl);
            if (valid(m)) t.blurSet = m;
        }
        if (t.scaleSet == null) {
            Method m = method(pickFor(scale, clsName), cl);
            if (valid(m)) t.scaleSet = m;
        }
    }

    private static List<MethodData> candidates(DexKitBridge b, ClassLoader cl, String setter, Class<?> known) {
        Map<String, MethodData> found = new LinkedHashMap<>();
        MethodMatcher delegate = new MethodMatcher().name(setter).paramTypes(View.class, float.class);
        MethodMatcher[] matchers = {
                new MethodMatcher().usingStrings(setter).paramTypes(float.class).returnType(void.class),
                new MethodMatcher().paramTypes(float.class).returnType(void.class).addInvoke(delegate)
        };
        for (MethodMatcher matcher : matchers) {
            MethodDataList list = safeMethods(b, FindMethod.create().matcher(matcher));
            if (list == null) continue;
            for (int i = 0; i < list.size(); i++) {
                MethodData md = list.get(i);
                try {
                    if (Modifier.isStatic(md.getModifiers())) continue;
                } catch (Throwable ignored) {
                    continue;
                }
                String cls = declaringClass(md);
                if (cls.isEmpty()) continue;
                if (known != null) {
                    if (!cls.equals(known.getName())) continue;
                } else if (!looksLikeBg(loadClass(cl, cls))) {
                    continue;
                }
                String name = md.getMethodName();
                String key = cls + "#" + (name == null ? "" : name);
                if (!found.containsKey(key)) found.put(key, md);
            }
        }
        return new ArrayList<>(found.values());
    }

    private static MethodData pickFor(List<MethodData> list, String clsName) {
        if (list == null) return null;
        MethodData hit = null;
        int count = 0;
        java.util.Set<String> names = new java.util.HashSet<>();
        for (MethodData md : list) {
            if (!clsName.equals(declaringClass(md))) continue;
            String n = md.getMethodName();
            if (!names.add(n == null ? "" : n)) continue;
            hit = md;
            count++;
        }
        return count == 1 ? hit : null;
    }

    private static boolean valid(Method m) {
        return m != null && !Modifier.isStatic(m.getModifiers())
                && m.getParameterCount() == 1
                && m.getParameterTypes()[0] == float.class
                && m.getReturnType() == void.class;
    }

    private static Method findMethod(Class<?> c, String name, Class<?>... params) {
        for (; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static Method method(MethodData md, ClassLoader cl) {
        if (md == null) return null;
        try {
            Method m = md.getMethodInstance(cl);
            m.setAccessible(true);
            return m;
        } catch (Throwable th) {
            Log.w(TAG, "systemui dexkit method load failed: " + md.getClassName()
                    + "." + md.getMethodName() + ": " + th);
            return null;
        }
    }

    private static MethodDataList safeMethods(DexKitBridge b, FindMethod q) {
        try {
            return b.findMethod(q);
        } catch (Throwable th) {
            Log.w(TAG, "systemui dexkit findMethod: " + th);
            return null;
        }
    }

    private static String declaringClass(MethodData m) {
        try {
            return String.valueOf(m.getDeclaredClassName());
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean looksLikeBg(Class<?> c) {
        if (c == null) return false;
        String n = c.getName();
        if (n.endsWith("VivoDynamicBlurBg") || n.contains("BlurBg")) return true;
        for (Class<?> s = c; s != null && s != Object.class; s = s.getSuperclass()) {
            if (s.getSimpleName().endsWith("VivoBackground")) return true;
            try {
                s.getDeclaredMethod("updateBgViewAlpha", float.class);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static Class<?> loadClass(ClassLoader cl, String name) {
        if (cl == null || name == null) return null;
        try {
            return cl.loadClass(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ApplicationInfo packageInfo(String pkg) {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            if (thread == null) return null;
            Object context = at.getMethod("getSystemContext").invoke(thread);
            if (!(context instanceof Context)) return null;
            return ((Context) context).getPackageManager().getApplicationInfo(pkg, 0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void saveCache(Properties p, Targets t) {
        try {
            if (t.bgClass != null) p.setProperty("cls", t.bgClass.getName());
            if (t.blurSet != null) p.setProperty("blur", t.blurSet.getName());
            if (t.scaleSet != null) p.setProperty("scale", t.scaleSet.getName());
        } catch (Throwable ignored) {
        }
    }

    private static boolean oppositeRole(String name, boolean plugin) {
        return (plugin ? SYS_BG : PLUGIN_BG).equals(name);
    }

    private static boolean loadCache(Properties p, ClassLoader cl, Targets t) {
        try {
            String clsName = p.getProperty("cls");
            if (clsName == null || clsName.isEmpty()) return false;
            if (t.bgClass != null && !clsName.equals(t.bgClass.getName())) return false;
            Targets candidate = new Targets();
            candidate.bgClass = loadClass(cl, clsName);
            if (candidate.bgClass == null) return false;
            String blur = p.getProperty("blur"), scale = p.getProperty("scale");
            if (blur == null || scale == null) return false;
            candidate.blurSet = findMethod(candidate.bgClass, blur, float.class);
            candidate.scaleSet = findMethod(candidate.bgClass, scale, float.class);
            if (!candidate.complete()) return false;
            t.bgClass = candidate.bgClass;
            t.blurSet = candidate.blurSet;
            t.scaleSet = candidate.scaleSet;
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
