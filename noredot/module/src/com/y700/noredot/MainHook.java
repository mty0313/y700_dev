package com.y700.noredot;

import android.content.Context;
import android.provider.Settings;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.List;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;

/**
 * 屏蔽「系统更新」小红点。
 *
 * 背景（2026-11-20 dexdump 核对 /system/priv-app/UDSEngine/UDSEngine.apk）：
 *   红点由 Settings / Launcher 读 secure 键 lenovo_ota_new_version_found 决定。
 *   该键唯一的写方是 tbengine：
 *     WorkFlowManager.updateOtaCurrentStat(Context, WorkFlow)
 *       -> utils.SystemSettings.putSecureSetting(Context, "lenovo_ota_new_version_found", Integer)
 *   workflow==NEW_VERSION_FOUND 写 1（亮红点），==INIT/REBOOT_INSTALL 写 0（灭红点）。
 *   “三天自动回收”（OtaPolicy.isLastNewVersionFoundTimeOver，3 天常量）是惰性分支，
 *   且 startDownload 会把时间戳清 0，实际永不触发，所以红点一直停在 1。
 *
 * 本模块只作用域 com.lenovo.tbengine（一个写方），不碰 settings/launcher（三个读方）：
 *   1) hook SystemSettings.putSecureSetting：凡是写 lenovo_ota_new_version_found，
 *      一律把值改成 0 —— 从此永远无法写回 1；
 *   2) hook OtaPolicyManager.getOtaPolicy(Context)：首次拿到 Context 时主动把该键清 0，
 *      这样模块装上后现存的红点立刻消失，不用等下一次写事件。
 *
 * 回滚：Vector 里关掉模块 + am force-stop com.lenovo.tbengine，或 adb uninstall com.y700.noredot。
 */
public final class MainHook extends XposedModule {
    private static final String TAG = "Y700NOREDOT";
    private static final String PKG = "com.lenovo.tbengine";
    private static final String KEY = "lenovo_ota_new_version_found";
    private static final String CLS_SETTINGS = "com.lenovo.tbengine.utils.SystemSettings";
    private static final String CLS_POLICY_MGR = "com.lenovo.tbengine.core.policy.OtaPolicyManager";

    private static volatile boolean clearedOnce = false;

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        if (!PKG.equals(param.getPackageName())) {
            return;
        }
        ClassLoader cl = param.getDefaultClassLoader();

        // (1) 掐写方：把 lenovo_ota_new_version_found 的值强制改成 0
        try {
            Class<?> cls = Class.forName(CLS_SETTINGS, false, cl);
            Method put = cls.getDeclaredMethod("putSecureSetting",
                    Context.class, String.class, Object.class);
            hook(put).setId("noredot:put")
                    .intercept(chain -> {
                        Object[] args = chain.getArgs().toArray();
                        boolean ours = args.length >= 3
                                && (args[1] instanceof String)
                                && KEY.equals(args[1]);
                        if (ours) {
                            args[2] = Integer.valueOf(0);
                        }
                        Object ret = chain.proceed(args);
                        if (ours) {
                            maybeClear(args[0]);
                        }
                        return ret;
                    });
            log(Log.INFO, TAG, "hooked " + CLS_SETTINGS + "#putSecureSetting");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook putSecureSetting failed", t);
        }

        // (2) 主动清一次：getOtaPolicy(Context) 首次调用时把键清 0（解锁即触发）
        try {
            Class<?> cls = Class.forName(CLS_POLICY_MGR, false, cl);
            Method get = cls.getDeclaredMethod("getOtaPolicy", Context.class);
            hook(get).setId("noredot:clear")
                    .intercept(chain -> {
                        Object ret = chain.proceed();
                        maybeClear(chain.getArg(0));
                        return ret;
                    });
            log(Log.INFO, TAG, "hooked " + CLS_POLICY_MGR + "#getOtaPolicy (one-time clear)");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook getOtaPolicy failed", t);
        }
    }

    /** 首次拿到 Context 时把现存的红点键清 0，之后不再重复。 */
    private void maybeClear(Object ctxObj) {
        if (clearedOnce || !(ctxObj instanceof Context)) {
            return;
        }
        try {
            Context ctx = (Context) ctxObj;
            int cur = Settings.Secure.getInt(ctx.getContentResolver(), KEY, 0);
            if (cur != 0) {
                Settings.Secure.putInt(ctx.getContentResolver(), KEY, 0);
                log(Log.INFO, TAG, "cleared " + KEY + ": " + cur + " -> 0");
            }
            clearedOnce = true;
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "maybeClear failed", t);
        }
    }
}
