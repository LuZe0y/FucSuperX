package io.github.luze0y.fucsuperx;

import android.content.pm.ApplicationInfo;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Properties;

import io.github.libxposed.api.XposedModule;

import org.luckypray.dexkit.DexKitBridge;

/**
 * DexKit 公共基础设施：懒加载 libdexkit.so、按目标 APK 生成缓存键与原子读写属性缓存。
 * 仅用于混淆或随 ROM 版本漂移的 Hook 目标；稳定未混淆入口仍按固定类名直接 Hook。
 */
final class DexKitSupport {
    private static final String TAG = "FucSuperX";
    private static final String CACHE_HEADER = "FucSuperX DexKit cache";
    private static volatile boolean nativeLoaded;

    private DexKitSupport() {
    }

    /** libdexkit.so 随模块 APK 安装到 nativeLibraryDir；模块类加载器找不到时按绝对路径加载。 */
    static synchronized void loadNative(XposedModule module) throws Throwable {
        if (nativeLoaded) return;
        try {
            try {
                System.loadLibrary("dexkit");
            } catch (UnsatisfiedLinkError e) {
                String dir = module == null ? null : module.getModuleApplicationInfo().nativeLibraryDir;
                if (dir == null) throw e;
                System.load(dir + "/libdexkit.so");
            }
            nativeLoaded = true;
        } catch (Throwable t) {
            Log.w(TAG, "dexkit: native library unavailable: " + t);
            throw t;
        }
    }

    /** 打开目标应用 APK 的 DexKit 会话；调用方负责 close。 */
    static DexKitBridge open(XposedModule module, ApplicationInfo ai) throws Throwable {
        if (ai == null || ai.sourceDir == null) throw new IllegalStateException("missing target apk path");
        loadNative(module);
        return DexKitBridge.create(ai.sourceDir);
    }

    /** 缓存键：查询版本 + APK 路径/大小/修改时间；系统应用更新后自动失效。 */
    static String apkKey(ApplicationInfo ai, int queryVer) {
        if (ai == null || ai.sourceDir == null) return "";
        File f = new File(ai.sourceDir);
        return queryVer + "|" + ai.sourceDir + "|" + f.length() + "|" + f.lastModified();
    }

    /** 缓存放在目标应用自己的设备加密目录；不可写时返回 null，由调用方静默忽略。 */
    static File cacheFile(ApplicationInfo ai, String name) {
        if (ai == null) return null;
        String dir = ai.deviceProtectedDataDir != null ? ai.deviceProtectedDataDir : ai.dataDir;
        return dir == null ? null : new File(dir, name);
    }

    static Properties readCache(File cache) {
        Properties p = new Properties();
        if (cache == null || !cache.isFile()) return p;
        try (FileInputStream in = new FileInputStream(cache)) {
            p.load(in);
        } catch (Throwable t) {
            Log.w(TAG, "dexkit cache read: " + t);
        }
        return p;
    }

    static void writeCache(File cache, Properties p) {
        if (cache == null) return;
        File parent = cache.getParentFile();
        if (parent == null) return;
        // 与 UpdaterHook 相同：先写临时文件再原子重命名，避免进程被杀留下半截缓存。
        File tmp = new File(parent, cache.getName() + "." + android.os.Process.myPid());
        boolean written = false;
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            p.store(out, CACHE_HEADER);
            written = true;
        } catch (Throwable t) {
            Log.w(TAG, "dexkit cache write: " + t);
        }
        if (!written || !tmp.renameTo(cache)) tmp.delete();
    }
}
