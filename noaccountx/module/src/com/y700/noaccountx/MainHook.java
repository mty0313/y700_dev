package com.y700.noaccountx;

import android.util.Log;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;

/**
 * 让设置左栏顶部的「账号和云服务」卡片不可用。
 *
 * 目标方法（2026-11-20 从设备上的 /system/priv-app/ZuiSettings/ZuiSettings.apk 反编译核对）：
 *
 *   com.lenovo.settings.homepage.controller.TopLevelLenovoAccountPreferenceController
 *     getAvailabilityStatus()I
 *       v2 = ZuiConfig.getBoolean(mContext, R.bool.zui_config_show_top_level_lenovo_account)
 *       if (LenovoUtils.isRowVersion()) return 3
 *       if (LenovoUtils.isCtaVersion())  return 3
 *       return v2 ? 0 : 3
 *
 * 直接返回 3（CONDITIONALLY_UNAVAILABLE）即可，和 Row/CTA 版本走同一条分支——
 * 框架会跳过这个 controller，卡片不显示。
 *
 * 为什么不再用 RRO：原来的 noaccount 模块是预装静态 overlay，依赖 KSU 把
 * /system 那层 overlay 挂进 com.android.settings 的 mount namespace。settings 是
 * uid 1000（system），KSU 的 app profile 对它不生效，能不能看见挂载完全取决于开机时
 * ksud 与 zygote 的先后（11-19 那次开机抢输了，模块从此静默失效，见
 * TB323FU_Y700_GEN5_2026.md §3.2 与 memory/2026-11-20.md）。
 * Vector 注入不依赖挂载，跨重启稳定。
 */
public final class MainHook extends XposedModule {
    private static final String TAG = "Y700NOACCT";
    private static final String PKG_SETTINGS = "com.android.settings";
    private static final String CLS_CONTROLLER =
            "com.lenovo.settings.homepage.controller.TopLevelLenovoAccountPreferenceController";
    /** com.android.settings.core.BasePreferenceController.CONDITIONALLY_UNAVAILABLE */
    private static final int CONDITIONALLY_UNAVAILABLE = 3;

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        if (!PKG_SETTINGS.equals(param.getPackageName())) {
            return;
        }
        try {
            Class<?> controller = Class.forName(CLS_CONTROLLER, false, param.getDefaultClassLoader());
            Method availability = controller.getDeclaredMethod("getAvailabilityStatus");
            hook(availability).setId("noacct:availability")
                    .intercept(chain -> CONDITIONALLY_UNAVAILABLE);
            log(Log.INFO, TAG, "hooked " + CLS_CONTROLLER + "#getAvailabilityStatus");
        } catch (Throwable t) {
            // 拿不到就什么都不做（卡片照旧显示），绝不能让设置崩掉
            log(Log.ERROR, TAG, "hook failed", t);
        }
    }
}
