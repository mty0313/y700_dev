package com.y700.rrn;

import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;

public final class MainHook extends XposedModule {
    static final String TAG = "Y700RRN";
    static final String PKG_GAME = "com.zui.game.service";
    static final String PKG_ZUIPP = "com.zui.pp";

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
