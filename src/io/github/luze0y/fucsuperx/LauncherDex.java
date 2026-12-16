package io.github.luze0y.fucsuperx;

import android.content.pm.ApplicationInfo;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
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
import org.luckypray.dexkit.result.FieldData;
import org.luckypray.dexkit.result.FieldDataList;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;
import org.luckypray.dexkit.wrap.DexClass;
import org.luckypray.dexkit.wrap.DexField;
import org.luckypray.dexkit.wrap.DexMethod;

/**
 * 桌面（com.bbk.launcher2）与应用液态玻璃 Hook 目标的 DexKit 解析器。
 *
 * 混淆/随版本漂移的目标（Dock 方法、Material SDK、c9.d.x、quickstep 过渡方法、Widget 宿主）
 * 通过 DexKit 按结构特征唯一命中并缓存到目标 APK 设备加密目录；命中缓存时不加载 native 库、
 * 不打开 DexKit。查询失败或无可信特征时回退到现有固定类名/反射路径，行为与 4.3.0 一致。
 */
final class LauncherDex {
    private static final String TAG = "FucSuperX";
    /** 搜索条件变化时递增，使旧缓存失效。 */
    private static final int QUERY_VER = 1;
    private static final String CACHE = "fucsuperx_dexkit_launcher.properties";

    private static final String[] DOCK_CLASSES = {
            "com.bbk.launcher2.ui.hotseat.NinePatchInsideBlurView",
            "com.bbk.launcher2.ui.hotseat.HotseatBlurView",
    };
    private static final String MATERIAL_CLASS = "com.spacesystem.materialsdk.b";
    private static final String BLUR_CLASS = "c9.d";
    private static final String HIBOARD_CONTROLLER = "com.android.quickstep.hiboard.HiBoardBlurControllerImpl";
    private static final String HIBOARD_BLUR_VIEW = "com.android.quickstep.views.TransitionBlurView";
    private static final String LAUNCHER_APP_WIDGET_HOST = "com.bbk.launcher2.widget.LauncherAppWidgetHostView";
    private static final String[] HOST_CLASSES = {
            LAUNCHER_APP_WIDGET_HOST,
            "com.bbk.launcher2.widget.LauncherAppWidgetView",
            "com.bbk.launcher2.widget.LauncherAppWidgetViewMain",
            "com.bbk.launcher2.widget.quickcard.LauncherCardHostRootView",
            "com.bbk.launcher2.widget.quickcard.LauncherQuickCardContainerView",
    };
    private static final String[] TEXT_HOST_CLASSES = {
            "com.bbk.launcher2.widget.quickcard.LauncherCardHostRootView",
            "com.bbk.launcher2.widget.quickcard.LauncherQuickCardContainerView",
    };

    private static volatile Targets targets;

    private LauncherDex() {
    }

    static final class Targets {
        Class<?> dockClass;
        Method dockMask;
        Method dockColor;
        Class<?> materialClass;
        Field materialView;
        Method materialAlpha;
        Method materialBlur;
        Method hiboardProgress;
        Method hiboardClarity;
        final List<Class<?>> widgetHosts = new ArrayList<>();
        final List<Class<?>> textHosts = new ArrayList<>();
    }

    /** 同一进程内只解析一次；多模块共用同一份结果。 */
    static Targets get(XposedModule module, ClassLoader cl, ApplicationInfo ai) {
        Targets t = targets;
        if (t != null) return t;
        synchronized (LauncherDex.class) {
            if (targets == null) targets = resolve(module, cl, ai);
            return targets;
        }
    }

    private static Targets resolve(XposedModule module, ClassLoader cl, ApplicationInfo ai) {
        File cache = DexKitSupport.cacheFile(ai, CACHE);
        String key = DexKitSupport.apkKey(ai, QUERY_VER);
        if (cache != null) {
            Properties p = DexKitSupport.readCache(cache);
            if (key.equals(p.getProperty("key"))) {
                Targets cached = new Targets();
                loadCache(p, cl, cached);
                fillDirect(cl, cached);
                Log.i(TAG, "launcher dexkit cache hit");
                return cached;
            }
        }

        Targets t = new Targets();
        DexKitBridge bridge = null;
        long start = SystemClock.uptimeMillis();
        try {
            bridge = DexKitSupport.open(module, ai);
            resolveDexKit(bridge, cl, t);
            Log.i(TAG, "launcher dexkit resolved in " + (SystemClock.uptimeMillis() - start) + " ms");
        } catch (Throwable e) {
            Log.w(TAG, "launcher dexkit unavailable, using fixed targets: " + e);
        } finally {
            if (bridge != null) {
                try {
                    bridge.close();
                } catch (Throwable ignored) {
                }
            }
        }
        fillDirect(cl, t);
        if (cache != null) {
            Properties out = new Properties();
            saveCache(out, t);
            if (!out.isEmpty()) {
                out.setProperty("key", key);
                DexKitSupport.writeCache(cache, out);
            }
        }
        return t;
    }

    // ---------------- DexKit queries ----------------

    private static void resolveDexKit(DexKitBridge b, ClassLoader cl, Targets t) {
        // 1. Dock 类与 q(float)/setColor(int)
        ClassData dock = resolveDockClass(b);
        if (dock != null) {
            t.dockClass = loadClass(cl, dock.getName());
            if (t.dockClass != null) {
                MethodData mask = hierarchyMethod(dock, "q", null, float.class);
                MethodData color = hierarchyMethod(dock, "setColor", null, int.class);
                t.dockMask = method(mask, cl);
                t.dockColor = method(color, cl);
            }
        }

        // 2. Material SDK builder：字段 View + b0(float)
        ClassData material = exactClass(b, MATERIAL_CLASS);
        if (!usableMaterial(material)) {
            ClassDataList classes = safeClasses(b, FindClass.create().searchPackages("com.spacesystem.materialsdk")
                    .matcher(new ClassMatcher().addFieldForType(View.class)
                            .addMethod(new MethodMatcher().paramTypes(float.class))));
            material = pickMaterial(classes);
        }
        if (usableMaterial(material)) {
            t.materialClass = loadClass(cl, material.getName());
            if (t.materialClass != null) {
                t.materialView = field(viewField(material, "a"), cl);
                t.materialAlpha = method(hierarchyMethod(material, "b0", null, float.class), cl);
            }
        }

        // 3. c9.d.x(View, float, boolean, float)：方法体包含 "setDockViewMaterialEffect"
        MethodData blur = uniqueMethod(b, FindMethod.create().matcher(new MethodMatcher()
                .usingStrings("setDockViewMaterialEffect")
                .paramTypes(View.class, float.class, boolean.class, float.class)));
        t.materialBlur = method(blur, cl);

        // 4. 负一屏滑动过渡：onHiBoardProgressed(float) -> setClarity(float, float)
        MethodData progress = namedMethod(b, "onHiBoardProgressed", void.class, "HiBoardBlurControllerImpl",
                float.class);
        if (progress == null) {
            MethodDataList invokes = safeMethods(b, FindMethod.create().matcher(new MethodMatcher()
                    .paramTypes(float.class).returnType(void.class)
                    .addInvoke(new MethodMatcher().name("setClarity").paramTypes(float.class, float.class))));
            progress = pick(invokes, void.class, float.class);
        }
        Method clarity = null;
        MethodData clarityData = namedMethod(b, "setClarity", void.class, "TransitionBlurView",
                float.class, float.class);
        if (clarityData == null) {
            MethodDataList blurViews = safeMethods(b, FindMethod.create().matcher(new MethodMatcher()
                    .paramTypes(float.class, float.class).returnType(void.class)
                    .declaredClass(new ClassMatcher().className("BlurView", StringMatchType.EndsWith, false))));
            clarityData = pick(blurViews, void.class, float.class, float.class);
        }
        if (progress != null) {
            Method m = method(progress, cl);
            if (m != null && m.getReturnType() == void.class) t.hiboardProgress = m;
        }
        if (clarityData != null) {
            Method m = method(clarityData, cl);
            if (m != null && m.getReturnType() == void.class && View.class.isAssignableFrom(m.getDeclaringClass())) {
                clarity = m;
            }
        }
        t.hiboardClarity = clarity;

        // 5. 桌面小组件宿主与 quickcard 宿主
        Set<String> widgetNames = new LinkedHashSet<>();
        Set<String> textNames = new LinkedHashSet<>();
        for (String n : HOST_CLASSES) {
            if (exactClass(b, n) != null) widgetNames.add(n);
        }
        for (String n : TEXT_HOST_CLASSES) {
            if (exactClass(b, n) != null) textNames.add(n);
        }
        ClassDataList subs = safeClasses(b, FindClass.create().searchPackages("com.bbk.launcher2")
                .matcher(new ClassMatcher().superClass("android.appwidget.AppWidgetHostView")));
        addNames(subs, widgetNames);
        ClassDataList byName = safeClasses(b, FindClass.create().searchPackages("com.bbk.launcher2")
                .matcher(new ClassMatcher().className("AppWidgetHostView", StringMatchType.EndsWith, false)));
        addNames(byName, widgetNames);
        MethodDataList info = safeMethods(b, FindMethod.create().searchPackages("com.bbk.launcher2")
                .matcher(new MethodMatcher().name("getAppWidgetInfo").paramCount(0)));
        if (info != null) {
            for (int i = 0; i < info.size(); i++) {
                String n = declaringClass(info.get(i));
                if (!n.isEmpty()) widgetNames.add(n);
            }
        }
        addClasses(cl, widgetNames, t.widgetHosts);
        addClasses(cl, textNames, t.textHosts);
    }

    private static ClassData resolveDockClass(DexKitBridge b) {
        ClassData exact = exactClass(b, DOCK_CLASSES);
        if (usableDock(exact)) return exact;
        ClassDataList sub = safeClasses(b, FindClass.create().searchPackages("com.bbk.launcher2")
                .matcher(new ClassMatcher().superClass("com.bbk.launcher2.ui.blur.NewBlurView")));
        ClassData hit = pickDock(sub);
        if (hit != null) return hit;
        sub = safeClasses(b, FindClass.create().searchPackages("com.bbk.launcher2")
                .matcher(new ClassMatcher().superClass("BlurView", StringMatchType.EndsWith, false)));
        return pickDock(sub);
    }

    private static boolean usableDock(ClassData c) {
        return c != null && (hierarchyMethod(c, "q", null, float.class) != null
                || hierarchyMethod(c, "setColor", null, int.class) != null);
    }

    private static ClassData pickDock(ClassDataList list) {
        if (list == null) return null;
        ClassData best = null;
        int score = 0, count = 0;
        for (int i = 0; i < list.size(); i++) {
            ClassData c = list.get(i);
            int s = (hierarchyMethod(c, "q", null, float.class) != null ? 1 : 0)
                    + (hierarchyMethod(c, "setColor", null, int.class) != null ? 1 : 0);
            if (s == 0) continue;
            for (String n : DOCK_CLASSES) if (n.equals(c.getName())) return c;
            if (s > score) {
                score = s;
                best = c;
                count = 1;
            } else if (s == score) {
                count++;
            }
        }
        return count == 1 ? best : null;
    }

    private static boolean usableMaterial(ClassData c) {
        return c != null && viewField(c, "a") != null
                && hierarchyMethod(c, "b0", null, float.class) != null;
    }

    private static ClassData pickMaterial(ClassDataList list) {
        if (list == null) return null;
        ClassData best = null;
        int count = 0;
        for (int i = 0; i < list.size(); i++) {
            ClassData c = list.get(i);
            if (!usableMaterial(c)) continue;
            if (MATERIAL_CLASS.equals(c.getName())) return c;
            best = c;
            count++;
        }
        return count == 1 ? best : null;
    }

    // ---------------- DexKit result helpers ----------------

    private static ClassData exactClass(DexKitBridge b, String... names) {
        for (String n : names) {
            try {
                ClassData c = b.getClassData(n);
                if (c != null) return c;
            } catch (Throwable ignored) {
            }
            try {
                ClassData c = b.getClassData("L" + n.replace('.', '/') + ";");
                if (c != null) return c;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static ClassDataList safeClasses(DexKitBridge b, FindClass q) {
        try {
            return b.findClass(q);
        } catch (Throwable t) {
            Log.w(TAG, "launcher dexkit findClass: " + t);
            return null;
        }
    }

    private static MethodDataList safeMethods(DexKitBridge b, FindMethod q) {
        try {
            return b.findMethod(q);
        } catch (Throwable t) {
            Log.w(TAG, "launcher dexkit findMethod: " + t);
            return null;
        }
    }

    private static MethodData uniqueMethod(DexKitBridge b, FindMethod q) {
        return unique(safeMethods(b, q));
    }

    private static MethodData unique(MethodDataList list) {
        return list != null && list.size() == 1 ? list.get(0) : null;
    }

    private static MethodData namedMethod(DexKitBridge b, String name, Class<?> ret, String classSuffix,
                                          Class<?>... params) {
        MethodDataList list = safeMethods(b, FindMethod.create().matcher(new MethodMatcher()
                .name(name).returnType(ret).paramTypes(params)));
        if (list == null) return null;
        if (list.size() == 1) return pick(list, ret, params);
        MethodData hit = null;
        int count = 0;
        for (int i = 0; i < list.size(); i++) {
            MethodData m = list.get(i);
            if (!matches(m, ret, params)) continue;
            if (classSuffix != null && !declaringClass(m).endsWith(classSuffix)) continue;
            hit = m;
            count++;
        }
        return count == 1 ? hit : null;
    }

    private static MethodData pick(MethodDataList list, Class<?> ret, Class<?>... params) {
        if (list == null) return null;
        MethodData hit = null;
        int count = 0;
        for (int i = 0; i < list.size(); i++) {
            MethodData m = list.get(i);
            if (matches(m, ret, params)) {
                hit = m;
                count++;
            }
        }
        return count == 1 ? hit : null;
    }

    private static MethodData hierarchyMethod(ClassData c, String preferred, Class<?> ret, Class<?>... params) {
        ClassData k = c;
        for (int depth = 0; k != null && depth < 8; depth++) {
            if ("java.lang.Object".equals(k.getName())) break;
            MethodDataList list;
            try {
                list = k.getMethods();
            } catch (Throwable t) {
                return null;
            }
            if (list != null) {
                MethodData unique = null;
                int count = 0;
                for (int i = 0; i < list.size(); i++) {
                    MethodData m = list.get(i);
                    if (Modifier.isStatic(m.getModifiers()) || !matches(m, ret, params)) continue;
                    if (preferred != null && preferred.equals(m.getMethodName())) return m;
                    unique = m;
                    count++;
                }
                if (preferred == null && count == 1) return unique;
            }
            k = superClass(k);
        }
        if (preferred != null) {
            // 方法名被混淆时只接受唯一签名匹配。
            k = c;
            for (int depth = 0; k != null && depth < 8; depth++) {
                if ("java.lang.Object".equals(k.getName())) break;
                MethodDataList list;
                try {
                    list = k.getMethods();
                } catch (Throwable t) {
                    return null;
                }
                if (list != null) {
                    MethodData unique = null;
                    int count = 0;
                    for (int i = 0; i < list.size(); i++) {
                        MethodData m = list.get(i);
                        if (Modifier.isStatic(m.getModifiers()) || !matches(m, ret, params)) continue;
                        unique = m;
                        count++;
                    }
                    if (count == 1) return unique;
                }
                k = superClass(k);
            }
        }
        return null;
    }

    private static String declaringClass(MethodData m) {
        try {
            return String.valueOf(m.getDeclaredClassName());
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static ClassData superClass(ClassData c) {
        try {
            return c.getSuperClass();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean matches(MethodData m, Class<?> ret, Class<?>... params) {
        try {
            if (ret != null && !ret.getName().equals(m.getReturnTypeName())) {
                ClassData r = m.getReturnType();
                if (r == null || !ret.getName().equals(r.getName())) return false;
            }
        } catch (Throwable t) {
            return false;
        }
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

    private static FieldData viewField(ClassData c, String preferred) {
        ClassData k = c;
        for (int depth = 0; k != null && depth < 8; depth++) {
            FieldDataList fields;
            try {
                fields = k.getFields();
            } catch (Throwable t) {
                return null;
            }
            if (fields != null) {
                FieldData unique = null;
                int count = 0;
                for (int i = 0; i < fields.size(); i++) {
                    FieldData f = fields.get(i);
                    if (Modifier.isStatic(f.getModifiers()) || !View.class.getName().equals(f.getTypeName())) continue;
                    if (preferred != null && preferred.equals(f.getFieldName())) return f;
                    unique = f;
                    count++;
                }
                if (count == 1) return unique;
            }
            k = superClass(k);
        }
        return null;
    }

    private static Method method(MethodData md, ClassLoader cl) {
        if (md == null) return null;
        try {
            Method m = md.getMethodInstance(cl);
            m.setAccessible(true);
            return m;
        } catch (Throwable t) {
            Log.w(TAG, "launcher dexkit method load failed: " + md.getClassName() + "." + md.getMethodName() + ": " + t);
            return null;
        }
    }

    private static Field field(FieldData fd, ClassLoader cl) {
        if (fd == null) return null;
        try {
            Field f = fd.getFieldInstance(cl);
            f.setAccessible(true);
            return f;
        } catch (Throwable t) {
            Log.w(TAG, "launcher dexkit field load failed: " + fd.getClassName() + "." + fd.getFieldName() + ": " + t);
            return null;
        }
    }

    private static Class<?> loadClass(ClassLoader cl, String name) {
        try {
            return cl.loadClass(name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void addNames(ClassDataList list, Set<String> out) {
        if (list == null) return;
        for (int i = 0; i < list.size(); i++) out.add(list.get(i).getName());
    }

    private static void addClasses(ClassLoader cl, Set<String> names, List<Class<?>> out) {
        for (String n : names) {
            Class<?> c = loadClass(cl, n);
            if (c != null && !out.contains(c)) out.add(c);
        }
    }

    // ---------------- 固定名称回退 ----------------

    private static void fillDirect(ClassLoader cl, Targets t) {
        if (t.dockClass == null) {
            for (String n : DOCK_CLASSES) {
                t.dockClass = loadClass(cl, n);
                if (t.dockClass != null) break;
            }
        }
        if (t.dockClass != null && View.class.isAssignableFrom(t.dockClass)) {
            if (t.dockMask == null) t.dockMask = directMethod(t.dockClass, "q", null, float.class);
            if (t.dockColor == null) t.dockColor = directMethod(t.dockClass, "setColor", null, int.class);
        }
        if (t.dockMask == null && t.dockClass != null) t.dockMask = uniqueDirect(t.dockClass, null, float.class);
        if (t.dockColor == null && t.dockClass != null) t.dockColor = uniqueDirect(t.dockClass, null, int.class);

        if (t.materialClass == null) t.materialClass = loadClass(cl, MATERIAL_CLASS);
        if (t.materialClass != null) {
            if (t.materialView == null) {
                Field f = directField(t.materialClass, "a");
                if (f != null && f.getType() == View.class) t.materialView = f;
            }
            if (t.materialView == null) t.materialView = uniqueViewField(t.materialClass);
            if (t.materialAlpha == null) t.materialAlpha = directMethod(t.materialClass, "b0", null, float.class);
            if (t.materialAlpha == null) t.materialAlpha = uniqueDirect(t.materialClass, null, float.class);
        }

        if (t.materialBlur == null) {
            Class<?> dc = loadClass(cl, BLUR_CLASS);
            if (dc != null) t.materialBlur = directMethod(dc, "x", null,
                    View.class, float.class, boolean.class, float.class);
        }

        if (t.hiboardProgress == null) {
            Class<?> c = loadClass(cl, HIBOARD_CONTROLLER);
            if (c != null) {
                Method m = directMethod(c, "onHiBoardProgressed", void.class, float.class);
                if (m != null && m.getReturnType() == void.class) t.hiboardProgress = m;
            }
        }
        if (t.hiboardClarity == null) {
            Class<?> c = loadClass(cl, HIBOARD_BLUR_VIEW);
            if (c != null && View.class.isAssignableFrom(c)) {
                Method m = directMethod(c, "setClarity", void.class, float.class, float.class);
                if (m != null && m.getReturnType() == void.class) t.hiboardClarity = m;
            }
        }

        for (String n : HOST_CLASSES) {
            Class<?> c = loadClass(cl, n);
            if (c != null && !t.widgetHosts.contains(c)) t.widgetHosts.add(c);
        }
        for (String n : TEXT_HOST_CLASSES) {
            Class<?> c = loadClass(cl, n);
            if (c != null && !t.textHosts.contains(c)) t.textHosts.add(c);
        }
    }

    private static Method directMethod(Class<?> cls, String name, Class<?> ret, Class<?>... params) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                if (ret != null && m.getReturnType() != ret) continue;
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Method uniqueDirect(Class<?> cls, Class<?> ret, Class<?>... params) {
        Method only = null;
        int count = 0;
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Method m : c.getDeclaredMethods()) {
                    if (Modifier.isStatic(m.getModifiers())
                            || (ret != null && m.getReturnType() != ret)
                            || m.getParameterCount() != params.length) continue;
                    boolean ok = true;
                    Class<?>[] p = m.getParameterTypes();
                    for (int i = 0; i < params.length; i++) {
                        if (p[i] != params[i]) {
                            ok = false;
                            break;
                        }
                    }
                    if (!ok) continue;
                    m.setAccessible(true);
                    only = m;
                    count++;
                }
            } catch (Throwable ignored) {
            }
            if (count > 1) return null;
            if (count == 1) return only;
        }
        return null;
    }

    private static Field directField(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Field uniqueViewField(Class<?> cls) {
        Field only = null;
        int count = 0;
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != View.class) continue;
                f.setAccessible(true);
                only = f;
                count++;
            }
            if (count > 1) return null;
            if (count == 1) return only;
        }
        return null;
    }

    // ---------------- 缓存读写 ----------------

    private static void loadCache(Properties p, ClassLoader cl, Targets t) {
        t.dockClass = cachedClass(p.getProperty("dock_cls"), cl);
        t.dockMask = cachedMethod(p.getProperty("dock_mask"), cl, "dock_mask");
        t.dockColor = cachedMethod(p.getProperty("dock_color"), cl, "dock_color");
        t.materialClass = cachedClass(p.getProperty("material_cls"), cl);
        t.materialView = cachedField(p.getProperty("material_view"), cl);
        t.materialAlpha = cachedMethod(p.getProperty("material_alpha"), cl, "material_alpha");
        t.materialBlur = cachedMethod(p.getProperty("material_blur"), cl, "material_blur");
        t.hiboardProgress = cachedMethod(p.getProperty("hiboard_progress"), cl, "hiboard_progress");
        t.hiboardClarity = cachedMethod(p.getProperty("hiboard_clarity"), cl, "hiboard_clarity");
        cachedClasses(p.getProperty("widget_hosts"), cl, t.widgetHosts);
        cachedClasses(p.getProperty("text_hosts"), cl, t.textHosts);
    }

    private static void saveCache(Properties p, Targets t) {
        putClass(p, "dock_cls", t.dockClass);
        putMethod(p, "dock_mask", t.dockMask);
        putMethod(p, "dock_color", t.dockColor);
        putClass(p, "material_cls", t.materialClass);
        putField(p, "material_view", t.materialView);
        putMethod(p, "material_alpha", t.materialAlpha);
        putMethod(p, "material_blur", t.materialBlur);
        putMethod(p, "hiboard_progress", t.hiboardProgress);
        putMethod(p, "hiboard_clarity", t.hiboardClarity);
        putClasses(p, "widget_hosts", t.widgetHosts);
        putClasses(p, "text_hosts", t.textHosts);
    }

    private static void putClass(Properties p, String key, Class<?> c) {
        if (c == null) return;
        try {
            p.setProperty(key, new DexClass(c).serialize());
        } catch (Throwable ignored) {
        }
    }

    private static void putMethod(Properties p, String key, Method m) {
        if (m == null) return;
        try {
            p.setProperty(key, new DexMethod(m).serialize());
        } catch (Throwable ignored) {
        }
    }

    private static void putField(Properties p, String key, Field f) {
        if (f == null) return;
        try {
            p.setProperty(key, new DexField(f).serialize());
        } catch (Throwable ignored) {
        }
    }

    private static void putClasses(Properties p, String key, List<Class<?>> classes) {
        if (classes == null || classes.isEmpty()) return;
        try {
            StringBuilder sb = new StringBuilder();
            for (Class<?> c : classes) {
                String s = new DexClass(c).serialize();
                if (s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(s);
            }
            if (sb.length() > 0) p.setProperty(key, sb.toString());
        } catch (Throwable ignored) {
        }
    }

    private static Class<?> cachedClass(String s, ClassLoader cl) {
        if (s == null || s.isEmpty()) return null;
        try {
            return DexClass.deserialize(s).getInstance(cl);
        } catch (Throwable t) {
            Log.w(TAG, "launcher dexkit cache class: " + t);
            return null;
        }
    }

    private static Method cachedMethod(String s, ClassLoader cl, String label) {
        if (s == null || s.isEmpty()) return null;
        try {
            Method m = DexMethod.deserialize(s).getMethodInstance(cl);
            m.setAccessible(true);
            return m;
        } catch (Throwable t) {
            Log.w(TAG, "launcher dexkit cache method " + label + ": " + t);
            return null;
        }
    }

    private static Field cachedField(String s, ClassLoader cl) {
        if (s == null || s.isEmpty()) return null;
        try {
            Field f = DexField.deserialize(s).getFieldInstance(cl);
            f.setAccessible(true);
            return f;
        } catch (Throwable t) {
            Log.w(TAG, "launcher dexkit cache field: " + t);
            return null;
        }
    }

    private static void cachedClasses(String s, ClassLoader cl, List<Class<?>> out) {
        if (s == null || s.isEmpty()) return;
        for (String line : s.split("\n")) {
            if (line.isEmpty()) continue;
            Class<?> c = cachedClass(line, cl);
            if (c != null && !out.contains(c)) out.add(c);
        }
    }
}
