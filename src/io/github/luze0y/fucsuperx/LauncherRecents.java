package io.github.luze0y.fucsuperx;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.graphics.Outline;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedInterface.Invoker;
import io.github.libxposed.api.XposedModule;

/** 桌面主进程中的多任务功能；插件初始化前安装 Hook，配置变化只刷新已跟踪的视图。 */
final class LauncherRecents {
    private static final String TAG = "FucSuperX";
    private static final String HOME = LauncherDock.PKG;
    private static final String PLUGIN = "com.vivo.recents";
    private static final String HUB = "com.android.quickstep.recents.plugin.RecentsPluginHub";
    private static final String ROOT = RecentsRules.ROOT;
    private static final long WALK_INTERVAL = 150L;

    private final XposedModule module;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<View, Integer> hiddenClear = new WeakHashMap<>();
    private final Map<Object, BottomCall> bottomCalls = new WeakHashMap<>();
    private final Map<View, ThumbnailState> thumbnails = new WeakHashMap<>();
    private final Map<View, TaskState> tasks = new WeakHashMap<>();
    private final Map<Class<?>, Method> taskSetters = new HashMap<>();
    private final Map<ClassLoader, Method> cornerMethods = new HashMap<>();
    private final Map<ClassLoader, PluginState> plugins = new HashMap<>();
    private final Set<Method> installedMethods = new HashSet<>();
    private final Map<View, Long> lastWalk = new WeakHashMap<>();
    private final Map<View, WeakReference<ViewTreeObserver>> observers = new WeakHashMap<>();
    private final Set<View> pendingWalks = Collections.newSetFromMap(new WeakHashMap<>());
    private final ThreadLocal<Boolean> changingVisibility = ThreadLocal.withInitial(() -> false);

    private ApplicationInfo launcherInfo;
    private volatile boolean installed;
    private volatile boolean hideClear;
    private volatile boolean cornerOn;
    private volatile int radiusDp = RecentsConfig.DEFAULT_RADIUS;

    private static final class PluginState {
        boolean fixed;
        boolean scanned;
        boolean complete;
    }

    private static final class BottomCall {
        final Method method;
        final Object[] args;

        BottomCall(Method method, Object[] args) {
            this.method = method;
            this.args = args;
        }
    }

    private static final class ThumbnailState {
        final ViewOutlineProvider provider;
        final boolean clip;
        float applied = Float.NaN;

        ThumbnailState(View view) {
            provider = view.getOutlineProvider();
            clip = view.getClipToOutline();
        }
    }

    private static final class TaskState {
        final float original;
        final boolean clip;
        float applied = Float.NaN;

        TaskState(float original, boolean clip) {
            this.original = original;
            this.clip = clip;
        }
    }

    private final ViewOutlineProvider thumbnailOutline = new ViewOutlineProvider() {
        @Override
        public void getOutline(View view, Outline outline) {
            int width = view.getWidth(), height = view.getHeight();
            if (width > 0 && height > 0) {
                outline.setRoundRect(0, 0, width, height,
                        Math.min(cornerPx(view.getContext()), Math.min(width, height) / 2f));
            }
        }
    };

    LauncherRecents(XposedModule module) {
        this.module = module;
    }

    void install(ClassLoader loader, ApplicationInfo info) {
        if (installed) return;
        installed = true;
        launcherInfo = info;
        loadConfig();
        hookActivityAndViews();
        hookVisibility();
        hookPluginHub(loader);
        Conf.subscribe(this::onConfigChanged);
        Log.i(TAG, "launcher recents: installed");
    }

    private void loadConfig() {
        hideClear = !"0".equals(Conf.get(RecentsConfig.HIDE_CLEAR, "1").trim());
        cornerOn = !"0".equals(Conf.get(RecentsConfig.CORNER_ON, "1").trim());
        radiusDp = RecentsConfig.radius(Conf.get(RecentsConfig.CORNER_RADIUS,
                String.valueOf(RecentsConfig.DEFAULT_RADIUS)));
    }

    private void onConfigChanged(String key) {
        if (!Conf.key(key).startsWith("recents_")) return;
        main.post(() -> {
            boolean wasHide = hideClear, wasCorner = cornerOn;
            loadConfig();
            if (wasHide && !hideClear) restoreClearBars();
            if (wasCorner && !cornerOn) restoreCorners();
            // 包含已离开当前视图树但仍被系统复用的卡片。
            for (View view : new ArrayList<>(tasks.keySet())) if (view != null) styleTask(view);
            for (View view : new ArrayList<>(thumbnails.keySet())) if (view != null) styleThumbnail(view);
            for (View root : new ArrayList<>(observers.keySet())) if (root != null) requestWalk(root);
        });
    }

    private void hookActivityAndViews() {
        try {
            Method resume = Activity.class.getDeclaredMethod("onResume");
            module.hook(resume).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                if (chain.getThisObject() instanceof Activity) {
                    Activity activity = (Activity) chain.getThisObject();
                    if (isHome(activity) && activity.getWindow() != null) observe(activity.getWindow().getDecorView());
                }
                return result;
            });
        } catch (Throwable t) {
            Log.w(TAG, "launcher recents: resume hook unavailable", t);
        }
        try {
            Method attached = View.class.getDeclaredMethod("onAttachedToWindow");
            module.hook(attached).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                if (chain.getThisObject() instanceof View) {
                    View view = (View) chain.getThisObject();
                    if (view.getClass().getName().startsWith(ROOT)) {
                        // super.onAttachedToWindow 可能在子类初始化结束前调用，延后遍历。
                        WeakReference<View> ref = new WeakReference<>(view);
                        main.post(() -> {
                            View current = ref.get();
                            if (current != null) observe(current.getRootView());
                        });
                    }
                }
                return result;
            });
        } catch (Throwable t) {
            Log.w(TAG, "launcher recents: attach hook unavailable", t);
        }
    }

    private static boolean isHome(Context context) {
        try {
            return context != null && HOME.equals(context.getPackageName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void hookVisibility() {
        try {
            Method visibility = View.class.getDeclaredMethod("setVisibility", int.class);
            module.hook(visibility).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (!hideClear || changingVisibility.get() || !(chain.getThisObject() instanceof View)) {
                    return chain.proceed();
                }
                View view = (View) chain.getThisObject();
                View target;
                synchronized (hiddenClear) {
                    target = hiddenClear.containsKey(view) ? view : null;
                }
                if (target == null && inRecents(view)) target = clearTarget(view);
                if (target == null) return chain.proceed();
                if (target == view) {
                    // 记录系统本次希望设置的状态，关闭功能后恢复最后一次请求。
                    synchronized (hiddenClear) {
                        hiddenClear.put(view, (Integer) chain.getArg(0));
                    }
                    return chain.proceed(new Object[]{View.GONE});
                }
                hideTarget(target);
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "launcher recents: visibility hook unavailable", t);
        }
    }

    private void hookPluginHub(ClassLoader loader) {
        try {
            Class<?> hub = Class.forName(HUB, false, loader);
            int count = 0;
            for (Method method : hub.getDeclaredMethods()) {
                boolean load = "onPluginLoaded".equals(method.getName()) && method.getParameterCount() == 3
                        && "com.android.systemui.plugins.RecentsPlugin".equals(method.getParameterTypes()[0].getName())
                        && Context.class.isAssignableFrom(method.getParameterTypes()[1]);
                boolean get = "getRecentsPlugin".equals(method.getName()) && method.getParameterCount() == 0;
                if (!load && !get) continue;
                module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    if (load) {
                        // 原方法会立即调用插件 create，必须在此前拦截圆角工厂。
                        accept(chain.getArg(0), chain.getArg(1) instanceof Context ? (Context) chain.getArg(1) : null);
                    }
                    Object result = chain.proceed();
                    if (get) accept(result, pluginContext(chain.getThisObject()));
                    return result;
                });
                count++;
            }
            Field field = findField(hub, "sInstance");
            Object existing = field == null ? null : field.get(null);
            Field plugin = findField(hub, "mRecentsPlugin");
            if (existing != null && plugin != null) accept(plugin.get(existing), pluginContext(existing));
            Log.i(TAG, "launcher recents: plugin hub hooks=" + count);
        } catch (Throwable t) {
            Log.w(TAG, "launcher recents: plugin hub unavailable", t);
        }
    }

    private static Context pluginContext(Object hub) {
        if (hub == null) return null;
        try {
            Field field = findField(hub.getClass(), "mPluginContext");
            Object context = field == null ? null : field.get(hub);
            return context instanceof Context ? (Context) context : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private synchronized void accept(Object plugin, Context context) {
        if (plugin == null || !plugin.getClass().getName().startsWith(ROOT)) return;
        try {
            ClassLoader loader = plugin.getClass().getClassLoader();
            if (loader == null) return;
            PluginState state = plugins.computeIfAbsent(loader, k -> new PluginState());
            if (!state.fixed) {
                boolean corner = hookCorner(loader);
                int bottom = hookBottom(loader);
                state.complete = corner && bottom == RecentsRules.BOTTOM.length;
                state.fixed = true;
            }
            if (!state.complete && !state.scanned && context != null) {
                ApplicationInfo info = context.getApplicationInfo();
                if (info == null || !PLUGIN.equals(info.packageName)) {
                    info = context.getPackageManager().getApplicationInfo(PLUGIN, 0);
                }
                if (info != null && PLUGIN.equals(info.packageName) && info.sourceDir != null) {
                    state.scanned = true;
                    for (Method method : RecentsDex.resolve(module, loader, info, launcherInfo)) {
                        if (RecentsDex.isCorner(method)) hookCornerMethod(method);
                        else if (RecentsDex.isBottom(method)) hookBottomMethod(method);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "launcher recents: plugin hook unavailable", t);
        }
    }

    private boolean hookCorner(ClassLoader loader) {
        try {
            Class<?> type = Class.forName(RecentsRules.CORNER, false, loader);
            return type.getClassLoader() == loader
                    && hookCornerMethod(type.getDeclaredMethod("get", Context.class, int.class));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean hookCornerMethod(Method method) {
        if (!RecentsDex.isCorner(method)) return false;
        if (installedMethods.contains(method)) return true;
        try {
            method.setAccessible(true);
            module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (!cornerOn || !(chain.getArg(0) instanceof Context)
                        || !RecentsConfig.cardMode((Integer) chain.getArg(1))) return chain.proceed();
                return cornerPx((Context) chain.getArg(0));
            });
            installedMethods.add(method);
            cornerMethods.put(method.getDeclaringClass().getClassLoader(), method);
            Log.i(TAG, "launcher recents: corner hook installed");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "launcher recents: corner hook unavailable", t);
            return false;
        }
    }

    private int hookBottom(ClassLoader loader) {
        int count = 0;
        for (String simple : RecentsRules.BOTTOM) {
            try {
                Class<?> type = Class.forName(ROOT + "actions." + simple, false, loader);
                if (type.getClassLoader() != loader) continue;
                boolean hooked = false;
                for (Method method : type.getDeclaredMethods()) {
                    if ("setActionsVisibility".equals(method.getName()) && hookBottomMethod(method)) hooked = true;
                }
                if (hooked) count++;
            } catch (Throwable ignored) {
                // ROM 版本间可能增删布局模式。
            }
        }
        return count;
    }

    private boolean hookBottomMethod(Method method) {
        if (!RecentsDex.isBottom(method)) return false;
        if (installedMethods.contains(method)) return true;
        try {
            method.setAccessible(true);
            module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object[] original = chain.getArgs().toArray();
                synchronized (bottomCalls) {
                    bottomCalls.put(chain.getThisObject(), new BottomCall(method, original));
                }
                if (!hideClear) return chain.proceed();
                Object[] hidden = original.clone();
                hidden[0] = Boolean.FALSE;
                return chain.proceed(hidden);
            });
            installedMethods.add(method);
            Log.i(TAG, "launcher recents: clear-bar hook " + method.getDeclaringClass().getSimpleName());
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "launcher recents: clear-bar hook unavailable", t);
            return false;
        }
    }

    private float cornerPx(Context context) {
        float density = 1f;
        try {
            density = context.getResources().getDisplayMetrics().density;
        } catch (Throwable ignored) {
        }
        return RecentsConfig.pixels(radiusDp, density);
    }

    private void observe(View root) {
        if (root == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> observe(root));
            return;
        }
        try {
            ViewTreeObserver observer = root.getViewTreeObserver();
            WeakReference<ViewTreeObserver> previous = observers.get(root);
            if (observer.isAlive() && (previous == null || previous.get() != observer)) {
                WeakReference<View> ref = new WeakReference<>(root);
                observer.addOnGlobalLayoutListener(() -> {
                    View current = ref.get();
                    if (current != null) requestWalk(current);
                });
                observers.put(root, new WeakReference<>(observer));
            }
            requestWalk(root);
        } catch (Throwable ignored) {
        }
    }

    private void requestWalk(View root) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> requestWalk(root));
            return;
        }
        if (root == null || !pendingWalks.add(root)) return;
        long elapsed = SystemClock.uptimeMillis() - lastWalk.getOrDefault(root, 0L);
        WeakReference<View> ref = new WeakReference<>(root);
        main.postDelayed(() -> {
            View current = ref.get();
            if (current == null) return;
            pendingWalks.remove(current);
            lastWalk.put(current, SystemClock.uptimeMillis());
            if (hideClear || cornerOn) walk(current);
        }, Math.max(0L, WALK_INTERVAL - elapsed));
    }

    private void walk(View view) {
        try {
            if (hideClear && inRecents(view)) {
                View target = clearTarget(view);
                if (target != null) hideTarget(target);
            }
            String name = view.getClass().getName();
            if (name.startsWith(ROOT)) {
                if (name.endsWith("TaskView")) styleTask(view);
                if (name.endsWith("TaskThumbnailView")) styleThumbnail(view);
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) walk(group.getChildAt(i));
            }
        } catch (Throwable ignored) {
        }
    }

    private void styleTask(View view) {
        try {
            TaskState state = tasks.get(view);
            if (!cornerOn && state == null) return;
            Method setter = taskSetters.get(view.getClass());
            if (setter == null) {
                setter = view.getClass().getMethod("setCornerRadius", float.class);
                setter.setAccessible(true);
                taskSetters.put(view.getClass(), setter);
            }
            if (cornerOn) {
                if (state == null) {
                    Float original = systemRadius(view);
                    if (original == null) return;
                    state = new TaskState(original, view.getClipToOutline());
                    tasks.put(view, state);
                }
                float target = cornerPx(view.getContext());
                if (Float.compare(state.applied, target) != 0) {
                    setter.invoke(view, target);
                    state.applied = target;
                    view.invalidateOutline();
                    view.invalidate();
                }
                if (view.getClipToOutline()) view.setClipToOutline(false);
            } else {
                Float original = systemRadius(view);
                setter.invoke(view, original == null ? state.original : original);
                view.setClipToOutline(state.clip);
                view.invalidateOutline();
                view.invalidate();
                tasks.remove(view);
            }
        } catch (Throwable ignored) {
        }
    }

    private Float systemRadius(View view) {
        Method method;
        synchronized (this) {
            method = cornerMethods.get(view.getClass().getClassLoader());
        }
        if (method != null) {
            try {
                Object result = module.getInvoker(method).setType(Invoker.Type.ORIGIN)
                        .invoke(null, view.getContext(), 1);
                if (result instanceof Float && Float.isFinite((Float) result)) return (Float) result;
            } catch (Throwable ignored) {
            }
        }
        try {
            Field field = findField(view.getClass(), "mCornerRadius");
            if (field != null && field.getType() == float.class) {
                float value = field.getFloat(view);
                if (Float.isFinite(value)) return value;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void styleThumbnail(View view) {
        try {
            ThumbnailState state = thumbnails.get(view);
            if (cornerOn) {
                if (state == null) {
                    state = new ThumbnailState(view);
                    thumbnails.put(view, state);
                }
                float target = cornerPx(view.getContext());
                boolean changed = view.getOutlineProvider() != thumbnailOutline || !view.getClipToOutline()
                        || Float.compare(state.applied, target) != 0;
                if (view.getOutlineProvider() != thumbnailOutline) view.setOutlineProvider(thumbnailOutline);
                if (!view.getClipToOutline()) view.setClipToOutline(true);
                if (changed) {
                    state.applied = target;
                    view.invalidateOutline();
                }
            } else if (state != null) {
                if (view.getOutlineProvider() == thumbnailOutline) view.setOutlineProvider(state.provider);
                view.setClipToOutline(state.clip);
                view.invalidateOutline();
                thumbnails.remove(view);
            }
        } catch (Throwable ignored) {
        }
    }

    private void restoreCorners() {
        for (View view : new ArrayList<>(tasks.keySet())) if (view != null) styleTask(view);
        for (View view : new ArrayList<>(thumbnails.keySet())) if (view != null) styleThumbnail(view);
    }

    private void hideTarget(View view) {
        synchronized (hiddenClear) {
            if (!hiddenClear.containsKey(view)) hiddenClear.put(view, view.getVisibility());
        }
        if (view.getVisibility() == View.GONE) return;
        changingVisibility.set(true);
        try {
            view.setVisibility(View.GONE);
        } finally {
            changingVisibility.remove();
        }
    }

    private void restoreClearBars() {
        List<Map.Entry<View, Integer>> views;
        synchronized (hiddenClear) {
            views = new ArrayList<>(hiddenClear.entrySet());
            hiddenClear.clear();
        }
        for (Map.Entry<View, Integer> entry : views) {
            View view = entry.getKey();
            if (view == null) continue;
            try {
                view.setVisibility(entry.getValue());
            } catch (Throwable ignored) {
            }
        }
        Map<Object, BottomCall> calls;
        synchronized (bottomCalls) {
            calls = new HashMap<>(bottomCalls);
        }
        // 重放系统最后一次原始参数，恢复被 false 参数拦截的布局模式及 alpha。
        for (Map.Entry<Object, BottomCall> entry : calls.entrySet()) {
            try {
                BottomCall call = entry.getValue();
                call.method.invoke(entry.getKey(), call.args);
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean inRecents(View view) {
        View current = view;
        for (int i = 0; i < 16 && current != null; i++) {
            if (current.getClass().getName().startsWith(ROOT)) return true;
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    private static View clearTarget(View view) {
        try {
            // 应用标题可能包含“清理”等文字，任务卡片内部不参与清除栏识别。
            View current = view;
            for (int i = 0; i < 16 && current != null; i++) {
                String name = current.getClass().getName();
                if (name.startsWith(ROOT) && (name.endsWith("TaskView") || name.endsWith("TaskThumbnailView"))) {
                    return null;
                }
                ViewParent parent = current.getParent();
                current = parent instanceof View ? (View) parent : null;
            }
            if (!hasClearMarker(view)) return null;
            ViewParent parent = view.getParent();
            if (parent instanceof ViewGroup && isSmallClearContainer((ViewGroup) parent)
                    && containsDirectClearText((ViewGroup) parent)) return (View) parent;
            return view;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isSmallClearContainer(ViewGroup group) {
        if (group.getChildCount() > 4) return false;
        String name = group.getClass().getName();
        return "android.widget.LinearLayout".equals(name) || "android.widget.FrameLayout".equals(name)
                || "android.widget.RelativeLayout".equals(name)
                || "androidx.constraintlayout.widget.ConstraintLayout".equals(name);
    }

    private static boolean containsDirectClearText(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof TextView && isClearText(((TextView) child).getText())) return true;
        }
        return false;
    }

    private static boolean hasClearMarker(View view) {
        if (isClearText(view.getContentDescription())
                || (view instanceof TextView && isClearText(((TextView) view).getText()))) return true;
        String name = view.getClass().getName();
        if (name.startsWith(ROOT) && name.contains("ClearAll")) return true;
        try {
            if (view.getId() != View.NO_ID) {
                String entry = view.getResources().getResourceEntryName(view.getId()).toLowerCase(Locale.ROOT);
                return entry.contains("clear") || entry.contains("clean");
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isClearText(CharSequence value) {
        if (value == null) return false;
        String text = value.toString().toLowerCase(Locale.ROOT);
        return text.contains("清除") || text.contains("清理") || text.contains("clear all")
                || text.contains("clear tasks") || text.contains("clean tasks") || text.contains("clean all");
    }
}
