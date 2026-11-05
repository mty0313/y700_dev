package com.y700.mon;

import android.util.Log;
import android.view.View;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/** IslandWindow 上的所有注入点。全部独立 try/catch，任何一处失败不影响宿主。 */
final class MonHooks {
    private static final String TAG = MainHook.TAG;
    private static final String CLS_ISLAND_WINDOW = "com.zui.game.service.ui.island.IslandWindow";
    private static final String CLS_HW_INFO_VIEW = "com.zui.game.service.ui.hw.FloatingHwInfoView";

    /** 挂上之后要做的动作，参数是宿主对象自身。 */
    private interface Reaction {
        void on(Object self) throws Throwable;
    }

    private MonHooks() {
    }

    static void install(XposedModule m, ClassLoader cl) {
        hookHwInfo(m, cl);
        hookIsland(m, cl);
    }

    /** 主目标：悬浮监控条。构造后第一次 attach 到 WindowManager 时接管。 */
    private static void hookHwInfo(XposedModule m, ClassLoader cl) {
        try {
            Class<?> c = Class.forName(CLS_HW_INFO_VIEW, false, cl);
            Method attach = c.getDeclaredMethod("onAttachedToWindow");
            m.hook(attach).setId("y700mon:hw").intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof View) {
                        Bar.takeoverHw((View) self);
                    }
                } catch (Throwable t) {
                    m.log(Log.ERROR, TAG, "hw takeover failed", t);
                }
                return result;
            });
            m.log(Log.INFO, TAG, "hooked FloatingHwInfoView.onAttachedToWindow");
        } catch (Throwable t) {
            m.log(Log.ERROR, TAG, "hook FloatingHwInfoView failed", t);
        }
    }

    private static void hookIsland(XposedModule m, ClassLoader cl) {
        Class<?> c;
        try {
            c = Class.forName(CLS_ISLAND_WINDOW, false, cl);
        } catch (Throwable t) {
            m.log(Log.ERROR, TAG, "IslandWindow not found", t);
            return;
        }

        // 三个「显示窗口」入口：进游戏、切横竖屏、更新形态都会走到其中一个
        hook(m, c, "showLeft", new Class<?>[0], Bar::takeoverIsland);
        hook(m, c, "showLandscape", new Class<?>[0], Bar::takeoverIsland);
        hook(m, c, "updateView", new Class<?>[]{int.class}, Bar::takeoverIsland);

        // 宿主按原生子项的可见性决定外层窗是否显示；我们把这些子项都 GONE 了，必须抢回来
        hook(m, c, "setHWInfoVisibility", new Class<?>[]{boolean.class}, Bar::enforce);
        hook(m, c, "setLeftHWInfoVisibility", new Class<?>[]{boolean.class}, Bar::enforce);
        hook(m, c, "updateLandscapeVisibility", new Class<?>[0], Bar::enforce);
        hook(m, c, "updateLeftRootVisibility", new Class<?>[0], Bar::enforce);
    }

    /** 统一挂载点：proceed 之后执行 reaction；proceed 与 reaction 的异常都只记日志不抛。 */
    private static void hook(XposedModule m, Class<?> c, String name, Class<?>[] types,
                             Reaction reaction) {
        try {
            Method target = c.getDeclaredMethod(name, types);
            m.hook(target).setId("y700mon:" + name).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    reaction.on(chain.getThisObject());
                } catch (Throwable t) {
                    m.log(Log.ERROR, TAG, name + " hook action failed", t);
                }
                return result;
            });
            m.log(Log.INFO, TAG, "hooked " + name);
        } catch (Throwable t) {
            m.log(Log.ERROR, TAG, "hook " + name + " failed", t);
        }
    }
}
