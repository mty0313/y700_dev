package com.y700.mon;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 通过 KGSL_IOCTL_DEVICE_SETPROPERTY(prop=0x0e, value=1) 恢复 pwrscale。
 * RE7 冷启动时 SDLThread 会用同一个 ioctl 把它关掉（不走 sysfs）。
 * 本模块运行在 com.zui.game.service（platform_app），同样能打开 /dev/kgsl-3d0。
 */
final class KgslFix {
    private static final String LIB = "liby700kgsl.so";
    private static final String APK_LIB = "lib/arm64-v8a/" + LIB;
    private static String apkPath;
    private static String libDir;
    private static boolean checked;
    private static volatile boolean ready;

    private static native int enablePwrscale();

    private KgslFix() {}

    static void setModulePaths(String apk, String nativeLibDir) {
        if (apk != null) apkPath = apk;
        if (nativeLibDir != null) libDir = nativeLibDir;
    }

    private static synchronized void ensureLoaded(Context ctx) {
        if (checked) return;
        checked = true;
        // 优先直接用模块安装后的 nativeLibraryDir（已解压的 liby700kgsl.so）。
        if (libDir != null) {
            File f = new File(libDir, LIB);
            if (f.isFile()) {
                try {
                    System.load(f.getAbsolutePath());
                    ready = true;
                    Log.i(MainHook.TAG, "kgsl JNI loaded from " + f);
                    return;
                } catch (Throwable t) {
                    Log.w(MainHook.TAG, "load from nativeLibraryDir failed: " + t);
                }
            }
        }
        // 兜底：从模块 APK 抽出到本进程 code_cache 再加载。
        try {
            if (apkPath == null) {
                Log.w(MainHook.TAG, "kgsl JNI: no module apk path");
                return;
            }
            File out = new File(ctx.getCodeCacheDir(), LIB);
            try (ZipFile z = new ZipFile(apkPath)) {
                ZipEntry e = z.getEntry(APK_LIB);
                if (e == null) return;
                try (InputStream in = z.getInputStream(e);
                     FileOutputStream os = new FileOutputStream(out)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                }
            }
            out.setReadable(true, false);
            System.load(out.getAbsolutePath());
            ready = true;
            Log.i(MainHook.TAG, "kgsl JNI loaded from cache " + out);
        } catch (Throwable t) {
            Log.e(MainHook.TAG, "kgsl JNI load failed", t);
        }
    }

    /** 尝试把 pwrscale 置回 1；返回 0 表示 ioctl 成功。 */
    static synchronized int enable(Context ctx) {
        if (ctx == null) return -1;
        if (!ready) ensureLoaded(ctx);
        if (!ready) return -1;
        int ret;
        try {
            ret = enablePwrscale();
        } catch (Throwable t) {
            ret = -1;
        }
        Log.i(MainHook.TAG, "kgsl setprop 0x0e=1 -> " + ret);
        return ret;
    }

}
