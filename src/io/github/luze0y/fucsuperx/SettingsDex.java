package io.github.luze0y.fucsuperx;

import android.content.pm.ApplicationInfo;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedModule;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.ClassDataList;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

/**
 * 设置首页入口（com.android.settings）混淆类/方法的目标解析。
 *
 * 当前 ROM 可直连的稳定目标仍优先直连；直连失败（ROM 更新导致 dashboard 混淆名变化）时，
 * 使用 DexKit 按 Tile 类型 / 参数个数 / List 参数等结构特征定位并校验，再回退原固定名称。
 * DexKit 失败不影响原有直连路径。
 */
final class SettingsDex {
    private static final String TAG = "FucSuperX";
    private static final String DASH = "com.vivo.settings.dashboard";
    private static final String TILE = "com.vivo.settings.settingslib.drawer.Tile";
    private static final String DASH_A = DASH + ".a";
    private static final String DASH_AB = DASH + ".a$b";
    private static final String DASH_H0 = DASH + ".h0";
    private static final String DASH_E = DASH + ".h0$e";
    private static final String DASH_H = DASH + ".h0$h";

    private SettingsDex() {
    }

    static final class Targets {
        Class<?> tileCls, aCls, bCls, adapterCls, eCls, hCls;
        Constructor<?> itemCtor;
        Field fItems, fItemObj, fVList, fItemView, fAdapterList, fLayoutField;
        Method setCats, bind, cardStyle;
        int layoutTile;
    }

    static Targets resolve(XposedModule module, ClassLoader cl, ApplicationInfo ai) throws Throwable {
        Targets t = new Targets();
        Throwable directError = null;
        try {
            direct(cl, t);
            validate(t);
            return t;
        } catch (Throwable e) {
            directError = e;
            Log.w(TAG, "settings direct targets incomplete, trying dexkit: " + e);
        }
        try {
            DexKitBridge bridge = DexKitSupport.open(module, ai);
            try {
                dexkit(bridge, cl, t);
            } finally {
                try {
                    bridge.close();
                } catch (Throwable ignored) {
                }
            }
            validate(t);
            Log.i(TAG, "settings dexkit targets resolved");
            return t;
        } catch (Throwable e) {
            Log.w(TAG, "settings dexkit targets failed: " + e);
        }
        throw directError != null ? directError : new NoSuchMethodException("settings dashboard targets");
    }

    // ---------------- 固定名称（当前 ROM 已验证路径） ----------------

    private static void direct(ClassLoader cl, Targets t) throws Throwable {
        if (t.tileCls == null) t.tileCls = cl.loadClass(TILE);
        if (t.aCls == null) t.aCls = cl.loadClass(DASH_A);
        if (t.bCls == null) t.bCls = cl.loadClass(DASH_AB);
        if (t.adapterCls == null) t.adapterCls = cl.loadClass(DASH_H0);
        if (t.eCls == null) t.eCls = cl.loadClass(DASH_E);
        if (t.hCls == null) t.hCls = cl.loadClass(DASH_H);

        if (t.itemCtor == null) {
            t.itemCtor = t.bCls.getDeclaredConstructor(Object.class, int.class, int.class);
            t.itemCtor.setAccessible(true);
        }
        if (t.fItems == null) t.fItems = acc(t.aCls.getDeclaredField("a"));
        if (t.fItemObj == null) t.fItemObj = acc(t.bCls.getDeclaredField("a"));
        if (t.fVList == null) t.fVList = acc(t.eCls.getDeclaredField("h"));
        if (t.fItemView == null) t.fItemView = findField(t.eCls, "itemView");
        if (t.fAdapterList == null) t.fAdapterList = acc(t.adapterCls.getDeclaredField("i"));
        if (t.fLayoutField == null) t.fLayoutField = acc(t.adapterCls.getDeclaredField("l"));
        if (t.layoutTile == 0 && t.fLayoutField != null) t.layoutTile = t.fLayoutField.getInt(null);
        if (t.setCats == null) t.setCats = findDeclared(t.adapterCls, "B", null, List.class, List.class);
        if (t.cardStyle == null) {
            for (Method m : t.eCls.getDeclaredMethods()) {
                if ("c".equals(m.getName()) && m.getParameterCount() == 2
                        && m.getParameterTypes()[1] == t.tileCls) {
                    t.cardStyle = acc(m);
                    break;
                }
            }
        }
        if (t.bind == null) {
            for (Method m : t.hCls.getDeclaredMethods()) {
                if ("e".equals(m.getName()) && m.getParameterCount() == 6
                        && m.getParameterTypes()[0] == t.tileCls) {
                    t.bind = acc(m);
                    break;
                }
            }
        }
    }

    private static void validate(Targets t) throws Throwable {
        if (t.tileCls == null || t.aCls == null || t.bCls == null || t.adapterCls == null
                || t.eCls == null || t.hCls == null || t.itemCtor == null
                || t.fItems == null || t.fItemObj == null || t.fVList == null || t.fItemView == null
                || t.fAdapterList == null || t.fLayoutField == null || t.setCats == null
                || t.bind == null || t.cardStyle == null) {
            throw new NoSuchMethodException("settings dashboard targets incomplete");
        }
    }

    // ---------------- DexKit 结构特征恢复 ----------------

    private static void dexkit(DexKitBridge b, ClassLoader cl, Targets t) throws Throwable {
        if (t.tileCls == null) {
            ClassData cd = exactClass(b, TILE);
            if (cd != null) t.tileCls = cl.loadClass(cd.getName());
            if (t.tileCls == null) t.tileCls = cl.loadClass(TILE);
        }

        resolveItemTargets(b, cl, t);
        resolveAdapterTargets(b, cl, t);
        resolveBindTarget(b, cl, t);
        resolveHolderTargets(b, cl, t);

        // 固定名称补齐：仅填充 DexKit 尚未解析的字段。
        try {
            direct(cl, t);
        } catch (Throwable ignored) {
        }
    }

    private static void resolveItemTargets(DexKitBridge b, ClassLoader cl, Targets t) {
        MethodData ctor = null;
        if (t.bCls == null) {
            MethodDataList list = safeMethods(b, FindMethod.create().searchPackages(DASH)
                    .matcher(new MethodMatcher().paramTypes(Object.class, int.class, int.class)));
            ctor = pickCtor(list, Object.class, int.class, int.class);
            if (ctor != null) {
                try {
                    t.bCls = cl.loadClass(declaringClass(ctor));
                } catch (Throwable ignored) {
                }
            }
            if (t.bCls == null) {
                try {
                    t.bCls = cl.loadClass(DASH_AB);
                } catch (Throwable ignored) {
                }
            }
        }
        if (t.bCls != null && t.itemCtor == null) {
            try {
                Constructor<?> c = t.bCls.getDeclaredConstructor(Object.class, int.class, int.class);
                c.setAccessible(true);
                t.itemCtor = c;
            } catch (Throwable ignored) {
            }
        }
        if (t.bCls != null && t.fItemObj == null) {
            t.fItemObj = pickField(t.bCls, "a", Object.class, false);
        }
        if (t.aCls == null) {
            String bn = t.bCls == null ? "" : t.bCls.getName();
            int dollar = bn.indexOf('$');
            if (dollar > 0) {
                try {
                    t.aCls = cl.loadClass(bn.substring(0, dollar));
                } catch (Throwable ignored) {
                }
            }
            if (t.aCls == null) {
                try {
                    t.aCls = cl.loadClass(DASH_A);
                } catch (Throwable ignored) {
                }
            }
        }
        if (t.aCls != null && t.fItems == null) {
            t.fItems = pickField(t.aCls, "a", List.class, false);
        }
    }

    private static void resolveAdapterTargets(DexKitBridge b, ClassLoader cl, Targets t) {
        if (t.setCats == null || t.adapterCls == null) {
            MethodDataList list = safeMethods(b, FindMethod.create().searchPackages(DASH)
                    .matcher(new MethodMatcher().paramTypes(List.class, List.class)));
            MethodData md = pickNamed(list, "B", List.class, List.class);
            if (md != null) {
                try {
                    Method m = md.getMethodInstance(cl);
                    m.setAccessible(true);
                    t.setCats = m;
                    t.adapterCls = m.getDeclaringClass();
                } catch (Throwable ignored) {
                }
            }
        }
        if (t.adapterCls != null) {
            if (t.setCats == null) {
                t.setCats = findDeclared(t.adapterCls, "B", null, List.class, List.class);
            }
            if (t.fAdapterList == null) {
                t.fAdapterList = pickField(t.adapterCls, "i", List.class, false);
            }
            if (t.fLayoutField == null) {
                t.fLayoutField = pickField(t.adapterCls, "l", int.class, true);
            }
            if (t.layoutTile == 0 && t.fLayoutField != null) {
                try {
                    t.layoutTile = t.fLayoutField.getInt(null);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void resolveBindTarget(DexKitBridge b, ClassLoader cl, Targets t) {
        if (t.bind != null && t.hCls != null) return;
        MethodDataList list = safeMethods(b, FindMethod.create().searchPackages(DASH)
                .matcher(new MethodMatcher().paramCount(6)));
        if (list != null) {
            MethodData hit = null;
            int count = 0;
            for (int i = 0; i < list.size(); i++) {
                MethodData m = list.get(i);
                if (Modifier.isStatic(m.getModifiers()) || !firstParam(m, t.tileCls)) continue;
                if ("e".equals(m.getMethodName())) {
                    hit = m;
                    count = 1;
                    break;
                }
                hit = m;
                count++;
            }
            if (count == 1 && hit != null) {
                try {
                    Method m = hit.getMethodInstance(cl);
                    m.setAccessible(true);
                    t.bind = m;
                    t.hCls = m.getDeclaringClass();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void resolveHolderTargets(DexKitBridge b, ClassLoader cl, Targets t) {
        if (t.eCls == null) {
            Set<String> names = new LinkedHashSet<>();
            if (t.adapterCls != null) {
                ClassDataList list = safeClasses(b, FindClass.create().searchPackages(DASH)
                        .matcher(new ClassMatcher().className(t.adapterCls.getName() + "$",
                                StringMatchType.StartsWith, false)));
                if (list != null) {
                    for (int i = 0; i < list.size(); i++) names.add(list.get(i).getName());
                }
            }
            if (names.isEmpty()) {
                MethodDataList list = safeMethods(b, FindMethod.create().searchPackages(DASH)
                        .matcher(new MethodMatcher().paramCount(2)));
                if (list != null) {
                    for (int i = 0; i < list.size(); i++) {
                        MethodData m = list.get(i);
                        if (paramCount(m) != 2 || !secondParam(m, t.tileCls)) continue;
                        String n = declaringClass(m);
                        if (!n.isEmpty()) names.add(n);
                    }
                }
            }
            for (String n : names) {
                Class<?> c;
                try {
                    c = cl.loadClass(n);
                } catch (Throwable e) {
                    continue;
                }
                Method style = styleMethod(c, t.tileCls);
                if (style != null) {
                    t.eCls = c;
                    t.cardStyle = style;
                    break;
                }
            }
        }
        if (t.eCls != null) {
            if (t.fVList == null) t.fVList = pickField(t.eCls, "h", null, false);
            if (t.fItemView == null) t.fItemView = findField(t.eCls, "itemView");
            if (t.cardStyle == null) t.cardStyle = styleMethod(t.eCls, t.tileCls);
        }
    }

    private static Method styleMethod(Class<?> c, Class<?> tile) {
        Method fallback = null;
        int count = 0;
        try {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getParameterCount() != 2 || m.getParameterTypes()[1] != tile) continue;
                m.setAccessible(true);
                if ("c".equals(m.getName())) return m;
                fallback = m;
                count++;
            }
        } catch (Throwable ignored) {
        }
        return count == 1 ? fallback : null;
    }

    // ---------------- DexKit 结果工具 ----------------

    private static ClassData exactClass(DexKitBridge b, String name) {
        try {
            ClassData c = b.getClassData(name);
            if (c != null) return c;
        } catch (Throwable ignored) {
        }
        try {
            return b.getClassData("L" + name.replace('.', '/') + ";");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ClassDataList safeClasses(DexKitBridge b, FindClass q) {
        try {
            return b.findClass(q);
        } catch (Throwable t) {
            Log.w(TAG, "settings dexkit findClass: " + t);
            return null;
        }
    }

    private static MethodDataList safeMethods(DexKitBridge b, FindMethod q) {
        try {
            return b.findMethod(q);
        } catch (Throwable t) {
            Log.w(TAG, "settings dexkit findMethod: " + t);
            return null;
        }
    }

    private static MethodData pickCtor(MethodDataList list, Class<?>... params) {
        if (list == null) return null;
        MethodData hit = null;
        int count = 0;
        for (int i = 0; i < list.size(); i++) {
            MethodData m = list.get(i);
            if (!m.isConstructor() || !paramsMatch(m, params)) continue;
            if (declaringClass(m).endsWith("$b")) return m;
            hit = m;
            count++;
        }
        return count == 1 ? hit : null;
    }

    private static MethodData pickNamed(MethodDataList list, String name, Class<?>... params) {
        if (list == null) return null;
        MethodData fallback = null;
        int count = 0;
        for (int i = 0; i < list.size(); i++) {
            MethodData m = list.get(i);
            if (Modifier.isStatic(m.getModifiers()) || !paramsMatch(m, params)) continue;
            if (name != null && name.equals(m.getMethodName())) return m;
            fallback = m;
            count++;
        }
        return count == 1 ? fallback : null;
    }

    private static boolean firstParam(MethodData m, Class<?> type) {
        if (type == null) return false;
        try {
            List<ClassData> p = m.getParamTypes();
            if (p != null && !p.isEmpty()) return type.getName().equals(p.get(0).getName());
        } catch (Throwable ignored) {
        }
        try {
            List<String> n = m.getParamTypeNames();
            return n != null && !n.isEmpty() && type.getName().equals(n.get(0));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean secondParam(MethodData m, Class<?> type) {
        if (type == null) return false;
        try {
            List<ClassData> p = m.getParamTypes();
            if (p != null && p.size() > 1) return type.getName().equals(p.get(1).getName());
        } catch (Throwable ignored) {
        }
        try {
            List<String> n = m.getParamTypeNames();
            return n != null && n.size() > 1 && type.getName().equals(n.get(1));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int paramCount(MethodData m) {
        try {
            List<ClassData> p = m.getParamTypes();
            if (p != null) return p.size();
        } catch (Throwable ignored) {
        }
        try {
            List<String> n = m.getParamTypeNames();
            if (n != null) return n.size();
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static boolean paramsMatch(MethodData m, Class<?>... params) {
        try {
            List<ClassData> p = m.getParamTypes();
            if (p != null) {
                if (p.size() != params.length) return false;
                boolean ok = true;
                for (int i = 0; i < params.length; i++) {
                    if (!params[i].getName().equals(p.get(i).getName())) {
                        ok = false;
                        break;
                    }
                }
                if (ok) return true;
            }
            List<String> names = m.getParamTypeNames();
            if (names == null || names.size() != params.length) return false;
            for (int i = 0; i < params.length; i++) {
                if (!params[i].getName().equals(names.get(i))) return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String declaringClass(MethodData m) {
        try {
            return String.valueOf(m.getDeclaredClassName());
        } catch (Throwable ignored) {
            return "";
        }
    }

    // ---------------- 反射工具 ----------------

    private static <T extends java.lang.reflect.AccessibleObject> T acc(T x) {
        x.setAccessible(true);
        return x;
    }

    private static Field pickField(Class<?> cls, String preferred, Class<?> type, boolean isStatic) {
        Field fallback = null;
        int count = 0;
        for (Field f : cls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) != isStatic) continue;
            if (type != null && f.getType() != type) continue;
            if (preferred != null && preferred.equals(f.getName())) {
                return acc(f);
            }
            fallback = acc(f);
            count++;
        }
        return count == 1 ? fallback : null;
    }

    private static Field findField(Class<?> c, String name) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                return acc(k.getDeclaredField(name));
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Method findDeclared(Class<?> c, String name, Class<?> ret, Class<?>... params) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(name, params);
                if (ret != null && m.getReturnType() != ret) continue;
                return acc(m);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }
}
