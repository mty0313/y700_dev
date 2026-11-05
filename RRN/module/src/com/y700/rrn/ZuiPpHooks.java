package com.y700.rrn;

import android.content.Context;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/**
 * 拦截 ZuiPP 的 GameExplore 兜底。
 *
 * 背景（y700gen5rr 项目实测）：新内核把 measured_fps 节点改成了
 * /sys/class/drm/card0-sde-crtc-0/measured_fps，而 ZuiPP 里硬编码的是
 * /sys/class/drm/sde-crtc-0/measured_fps；同时 getGamePollingFeatureEnabled()
 * 恒为 false。两条都坏 → mGameExploreEnabled=false → 进游戏 3~6 秒后走
 * setGameExplore 的 else 分支，无脑投 VOTE_GAME_REQUEST = 最大档 165，
 * 把先前的 force 值顶掉。这是“三角洲锁 165”的根因。
 *
 * 本类在 com.zui.pp 进程内、只在包名匹配 ext_force_refresh_rate_list 时，
 * 用锁定值替换这次兜底投票；不改 sysfs 路径、不改 APK。
 *
 * 需要把 com.zui.pp 手动加入 Vector 作用域，默认 scope.list 不含它。
 */
final class ZuiPpHooks {
    private ZuiPpHooks() {
    }

    static void install(XposedModule m, ClassLoader cl) {
        try {
            Class<?> explore = Class.forName(
                    "com.zui.performance.refreshratecenter.RefreshRateGameExploreManager", false, cl);
            Method target = explore.getDeclaredMethod("setGameExplore", String.class, boolean.class);
            m.hook(target).setId("y700:explore").intercept(chain -> {
                Object[] args = chain.getArgs().toArray();
                String pkg = args.length > 0 && args[0] instanceof String ? (String) args[0] : null;
                boolean enable = args.length > 1 && Boolean.TRUE.equals(args[1]);

                if (enable && pkg != null) {
                    Context ctx = appContext();
                    int rate = RateStore.lockedFromSystem(ctx, pkg);
                    if (rate > 0 && vote(cl, rate)) {
                        m.log(Log.INFO, MainHook.TAG, "explore fallback " + pkg + " -> " + rate);
                        return null;
                    }
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            m.log(Log.ERROR, MainHook.TAG, "hook setGameExplore failed", t);
        }
    }

    /** ZuiPP 是 PERSISTENT 进程，这里只能借 ActivityThread 拿 application。 */
    private static Context appContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 用 ZuiPP 自己的投票通道写锁定值，走 VOTE_GAME_REQUEST 槽。 */
    private static boolean vote(ClassLoader cl, int rate) {
        try {
            Class<?> mgrCls = Class.forName("com.zui.performance.refreshratecenter.RefreshRateManager", false, cl);
            Object mgr = mgrCls.getMethod("getInstance").invoke(null);
            Field voteField = mgrCls.getField("VOTE_GAME_REQUEST");
            int vote = voteField.getInt(null);
            mgrCls.getMethod("setRefreshRate", String.class, int.class)
                    .invoke(mgr, String.valueOf(rate), vote);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
