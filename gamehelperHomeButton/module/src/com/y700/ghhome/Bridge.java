package com.y700.ghhome;

import android.content.Context;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/**
 * 宿主进程里的反射 / 日志工具。
 *
 * 约定：这一层的每个方法都自己吞异常并返回 null / false——hook 里漏一个异常就会带崩宿主，
 * 而宿主是系统 priv-app，崩了用户只会看到「游戏助手闪退」。
 */
final class Bridge {
    static final String TAG = "Y700HOME";

    private static final String HOST_APP = "com.zui.game.service.App";

    private static XposedModule sModule;
    private static ClassLoader sCl;
    private static Context sApp;
    private static boolean sAppErrorLogged;

    private Bridge() {
    }

    static void init(XposedModule m, ClassLoader cl) {
        sModule = m;
        sCl = cl;
    }

    static void log(String msg) {
        if (sModule != null) {
            sModule.log(Log.INFO, TAG, msg);
        } else {
            Log.i(TAG, msg);
        }
    }

    static void err(String msg, Throwable t) {
        if (sModule != null) {
            sModule.log(Log.ERROR, TAG, msg, t);
        } else {
            Log.e(TAG, msg, t);
        }
    }

    static Class<?> cls(String name) throws ClassNotFoundException {
        return Class.forName(name, false, sCl);
    }

    /**
     * Application。
     *
     * 面板每次展开都会调一次，所以结果缓存；失败不缓存（可能只是调用得太早），
     * 但日志只打一次，避免开面板刷屏。
     *
     * 优先读宿主自己的 App.mInstance（公开静态字段，零 hidden-api 风险），
     * 拿不到再退回 ActivityThread.currentApplication()。
     */
    static Context app() {
        if (sApp != null) {
            return sApp;
        }
        Object hostApp = staticField(clsQuietly(HOST_APP), "mInstance");
        if (hostApp instanceof Context) {
            sApp = (Context) hostApp;
            return sApp;
        }
        try {
            Method m = Class.forName("android.app.ActivityThread").getMethod("currentApplication");
            Object o = m.invoke(null);
            if (o instanceof Context) {
                sApp = (Context) o;
            }
        } catch (Throwable t) {
            if (!sAppErrorLogged) {
                sAppErrorLogged = true;
                err("currentApplication 取不到", t);
            }
        }
        return sApp;
    }

    private static Class<?> clsQuietly(String name) {
        try {
            return sCl == null ? Class.forName(name) : Class.forName(name, false, sCl);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object staticField(Class<?> cls, String name) {
        if (cls == null) {
            return null;
        }
        try {
            return cls.getField(name).get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 读字段（沿父类找）。读不到返回 null。 */
    static Object field(Object target, String name) {
        if (target == null) {
            return null;
        }
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
                // 继续往上找
            } catch (Throwable t) {
                err("读字段 " + name + " 失败", t);
                return null;
            }
        }
        return null;
    }

    /**
     * 调单参方法（含 protected、含父类声明的方法），成功返回 true。
     *
     * MutableLiveData.setValue 是 protected，getMethods() 看不到，必须沿类层次 getDeclaredMethods()；
     * 命中后只调一次、失败也不再找同名重载，避免同一次调用被执行两遍。
     */
    static boolean invoke(Object target, String method, Object arg) {
        if (target == null || arg == null) {
            return false;
        }
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(method) || m.getParameterCount() != 1) {
                    continue;
                }
                if (!m.getParameterTypes()[0].isAssignableFrom(arg.getClass())) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    m.invoke(target, arg);
                    return true;
                } catch (Throwable t) {
                    err("调用 " + method + " 失败", t);
                    return false;
                }
            }
        }
        return false;
    }
}
