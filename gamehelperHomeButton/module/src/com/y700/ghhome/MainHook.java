package com.y700.ghhome;

import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;

/**
 * 入口：只在游戏助手进程里生效。
 *
 * onPackageLoaded 对「每个被作用域的包」各调一次，一个进程里可能先后加载多个包，
 * 所以 Bridge 只对目标包初始化——否则后加载的包会把 ClassLoader 换掉，
 * 之后所有 Class.forName 都会落空，模块表现为「日志有、按钮没有」。
 */
public final class MainHook extends XposedModule {
    static final String PKG_GAME = "com.zui.game.service";

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        String pkg = param.getPackageName();
        if (!PKG_GAME.equals(pkg)) {
            return;
        }
        Bridge.init(this, param.getDefaultClassLoader());
        Bridge.log("loaded " + pkg);
        try {
            Hooks.install(this, param.getDefaultClassLoader());
        } catch (Throwable t) {
            log(Log.ERROR, Bridge.TAG, "install failed", t);
        }
    }
}
