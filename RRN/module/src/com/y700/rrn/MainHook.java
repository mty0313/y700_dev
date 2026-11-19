package com.y700.rrn;

import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;

public final class MainHook extends XposedModule {
    static final String TAG = "Y700RRN";
    static final String PKG_GAME = "com.zui.game.service";
    static final String PKG_ZUIPP = "com.zui.pp";
    /** 诊断日志总开关：默认关闭，只留错误与 re-pin 结果；排查时改成 true 重构建即可。 */
    static final boolean DEBUG = false;

    public MainHook() {
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        String pkg = param.getPackageName();
        log(Log.INFO, TAG, "loaded " + pkg);
        try {
            if (PKG_GAME.equals(pkg)) {
                Hooks.install(this, param.getDefaultClassLoader());
            } else if (PKG_ZUIPP.equals(pkg)) {
                ZuiPpHooks.install(this, param.getDefaultClassLoader());
            }
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "install failed for " + pkg, t);
        }
    }
}
