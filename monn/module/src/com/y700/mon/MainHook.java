package com.y700.mon;

import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;

/**
 * y700monn：接管游戏助手「灵动岛」监控条 UI。
 * 作用域只有 com.zui.game.service。
 */
public final class MainHook extends XposedModule {
    static final String TAG = "Y700MON";
    static final String PKG_GAME = "com.zui.game.service";

    public MainHook() {
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        String pkg = param.getPackageName();
        log(Log.INFO, TAG, "loaded " + pkg);
        if (!PKG_GAME.equals(pkg)) return;
        try {
            MonHooks.install(this, param.getDefaultClassLoader());
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "install failed", t);
        }
    }
}
