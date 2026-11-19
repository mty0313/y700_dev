package com.y700.rrn;

import android.content.Context;
import android.util.Log;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

final class Hooks {
    private Hooks() {
    }

    static void install(XposedModule m, ClassLoader cl) {
        hookGameStart(m, cl);
        hookGameHelper(m, cl);
        hookGameExit(m, cl);
        hookSetPeakFps(m, cl);
        hookSettingsUi(m, cl);
        hookBack(m, cl);
        m.log(Log.INFO, MainHook.TAG, "hooks installed");
    }

    /** 兜底：onGameAppStart 在部分启动路径里不回调，initGameHelper 一定会带包名执行。 */
    private static void hookGameHelper(XposedModule m, ClassLoader cl) {
        try {
            Class<?> c = Class.forName("com.zui.game.service.GameHelperService", false, cl);
            Method init = c.getDeclaredMethod("initGameHelper", String.class);
            m.hook(init).setId("y700:init").intercept(chain -> {
                try {
                    Object[] args = chain.getArgs().toArray();
                    if (chain.getThisObject() instanceof Context && args.length > 0 && args[0] instanceof String) {
                        Context ctx = (Context) chain.getThisObject();
                        String pkg = (String) args[0];
                        Ctx.set(ctx, pkg);
                        Pinner.schedule(ctx, pkg);
                        if (MainHook.DEBUG) {
                            m.log(Log.INFO, MainHook.TAG, "initGameHelper " + pkg);
                        }
                    }
                } catch (Throwable t) {
                    m.log(Log.ERROR, MainHook.TAG, "record init pkg failed", t);
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            m.log(Log.ERROR, MainHook.TAG, "hook initGameHelper failed", t);
        }
    }

    /** 部分启动路径不回调 onGameAppStart；保留作兜底，主入口是 initGameHelper。 */
    private static void hookGameStart(XposedModule m, ClassLoader cl) {
        try {
            Class<?> c = Class.forName("com.zui.game.service.GameHelperService", false, cl);
            Method target = c.getDeclaredMethod("onGameAppStart", String.class, String.class);
            m.hook(target).setId("y700:start").intercept(chain -> {
                Object self = chain.getThisObject();
                String pkg = null;
                try {
                    Object[] args = chain.getArgs().toArray();
                    if (self instanceof Context && args.length > 0 && args[0] instanceof String) {
                        pkg = (String) args[0];
                        Ctx.set((Context) self, pkg);
                        if (MainHook.DEBUG) {
                            m.log(Log.INFO, MainHook.TAG, "onGameAppStart " + pkg);
                        }
                    }
                } catch (Throwable t) {
                    m.log(Log.ERROR, MainHook.TAG, "record game start failed", t);
                }
                Object result = chain.proceed();
                try {
                    if (self instanceof Context && pkg != null) {
                        Pinner.schedule((Context) self, pkg);
                    }
                } catch (Throwable t) {
                    m.log(Log.ERROR, MainHook.TAG, "schedule re-pin failed", t);
                }
                return result;
            });
        } catch (Throwable t) {
            m.log(Log.ERROR, MainHook.TAG, "hook onGameAppStart failed", t);
        }
    }

    /** 退游戏：先清包名，让 onGameAppExit 内部的 peak 恢复走原逻辑。 */
    private static void hookGameExit(XposedModule m, ClassLoader cl) {
        try {
            Class<?> c = Class.forName("com.zui.game.service.GameHelperService", false, cl);
            Method target = c.getDeclaredMethod("onGameAppExit", String.class, String.class);
            m.hook(target).setId("y700:exit").intercept(chain -> {
                try {
                    Pinner.cancel();
                } catch (Throwable ignored) {
                }
                try {
                    Object self = chain.getThisObject();
                    Object[] args = chain.getArgs().toArray();
                    if (self instanceof Context) {
                        Ctx.clear((Context) self, args.length > 0 && args[0] instanceof String ? (String) args[0] : null);
                        if (MainHook.DEBUG) {
                            m.log(Log.INFO, MainHook.TAG, "onGameAppExit " + (args.length > 0 ? args[0] : null));
                        }
                    }
                } catch (Throwable t) {
                    m.log(Log.ERROR, MainHook.TAG, "clear game ctx failed", t);
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            m.log(Log.ERROR, MainHook.TAG, "hook onGameAppExit failed", t);
        }
    }

    /** 运行时层：把厂商写下去的峰值替换成锁定值。 */
    private static void hookSetPeakFps(XposedModule m, ClassLoader cl) {
        try {
            Class<?> c = Class.forName("com.zui.util.SettingsValueUtilKt", false, cl);
            Method target = c.getDeclaredMethod("setPeakFps", Context.class, int.class);
            m.hook(target).setId("y700:fps").intercept(chain -> {
                Object[] args;
                try {
                    args = chain.getArgs().toArray();
                    if (args.length > 1 && args[0] instanceof Context) {
                        Context ctx = (Context) args[0];
                        String pkg = Ctx.get(ctx);
                        int lock = RateStore.lockedRate(ctx, pkg);
                        if (lock > 0) {
                            args[1] = lock;
                            if (MainHook.DEBUG) {
                                m.log(Log.INFO, MainHook.TAG,
                                        "setPeakFps pkg=" + pkg + " lock=" + lock);
                            }
                        }
                    }
                } catch (Throwable t) {
                    m.log(Log.ERROR, MainHook.TAG, "rewrite peak fps failed", t);
                    return chain.proceed();
                }
                return chain.proceed(args);
            });
        } catch (Throwable t) {
            m.log(Log.ERROR, MainHook.TAG, "hook setPeakFps failed", t);
        }
    }

    private static void hookSettingsUi(XposedModule m, ClassLoader cl) {
        try {
            Class<?> c = Class.forName("com.zui.ugame.gamesetting.ui.options.SaverGameSettingsExtension", false, cl);
            // 在 initPreference 之前插入，才能进入分类的首尾 key 列表与依赖链
            Method target = c.getDeclaredMethod("initPreference");
            m.hook(target).setId("y700:ui").intercept(chain -> {
                try {
                    SettingsUi.attach(chain.getThisObject(), cl);
                } catch (Throwable t) {
                    m.log(Log.ERROR, MainHook.TAG, "attach settings ui failed", t);
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            m.log(Log.ERROR, MainHook.TAG, "hook settings ui failed", t);
        }
    }

    /**
     * 整页模式的返回：宿主没有把子页交给 FragmentManager，所以退栈要自己做。
     * OptionActivity 的关闭按钮和系统返回手势都汇聚到 OnBackPressedDispatcher.onBackPressed，
     * 命中“锁定刷新率”整页时还原上级 PreferenceScreen 并吞掉这次返回。
     */
    private static void hookBack(XposedModule m, ClassLoader cl) {
        try {
            Class<?> c = Class.forName("androidx.activity.OnBackPressedDispatcher", false, cl);
            Method target = c.getDeclaredMethod("onBackPressed");
            m.hook(target).setId("y700:back").intercept(chain -> {
                try {
                    if (SettingsUi.handleBack()) {
                        return null;
                    }
                } catch (Throwable t) {
                    m.log(Log.ERROR, MainHook.TAG, "restore page failed", t);
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            m.log(Log.ERROR, MainHook.TAG, "hook back failed", t);
        }
    }
}
