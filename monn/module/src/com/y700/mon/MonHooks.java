package com.y700.mon;

import android.content.pm.ApplicationInfo;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/**
 * FloatingHwInfoView 上的两个注入点。各自独立 try/catch，任何一处失败都不影响宿主。
 *
 * 这里**只观察、不改宿主的判断**：
 *   - onAttachedToWindow → 挂上自己的 UI（proceed 之后，宿主的布局已经就绪）；
 *   - onTouchEvent        → 决定这一笔手势透不透传（见 {@link Bar#handleTouch}）。
 *
 * 曾经还挂过 IslandWindow（游戏助手「游戏视野」的灵动岛形态）的 showLeft / showLandscape /
 * updateView / setHWInfoVisibility 等六个入口，用来把宿主的可见性判断顶回 VISIBLE。
 * 那条分支在本 ROM 上接管后只能得到一排 "--"（NOTES §20），已整体删除；
 * 相应地「忽略宿主 setHWInfoVisibility(false)」的问题也不存在了。
 */
final class MonHooks {
    private static final String TAG = MainHook.TAG;
    private static final String CLS_HW_INFO_VIEW = "com.zui.game.service.ui.hw.FloatingHwInfoView";

    private MonHooks() {
    }

    static void install(XposedModule m, ClassLoader cl) {
        try {
            ApplicationInfo ai = m.getModuleApplicationInfo();
            if (ai != null) KgslFix.setModulePaths(ai.sourceDir, ai.nativeLibraryDir);
        } catch (Throwable ignored) {
        }
        hookHwInfo(m, cl);
        hookTouch(m, cl);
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

    /**
     * 触摸：单击（收缩到某一组）与双击（吸附/取消吸附）都从这里进。
     *
     * 是否吞掉事件由 `Bar.onTouch` 按"这一笔手势开始时的状态"决定：
     * 悬浮态一般不吞，宿主的拖动照常走；吸附态整段吞掉，宿主收不到 ACTION_DOWN，也就拖不动窗口。
     */
    private static void hookTouch(XposedModule m, ClassLoader cl) {
        try {
            Class<?> c = Class.forName(CLS_HW_INFO_VIEW, false, cl);
            Method touch = c.getDeclaredMethod("onTouchEvent", MotionEvent.class);
            m.hook(touch).setId("y700mon:touch").intercept(chain -> {
                Object self = chain.getThisObject();
                Object arg = null;
                try {
                    arg = chain.getArg(0);
                    if (self instanceof View && arg instanceof MotionEvent
                            && Bar.handleTouch((View) self, (MotionEvent) arg)) {
                        return true;                    // 这一笔手势归我们，宿主收不到
                    }
                } catch (Throwable t) {
                    m.log(Log.ERROR, TAG, "touch hook failed", t);
                }
                Object result = chain.proceed();
                try {
                    // 宿主处理完再看一眼：手指抬起时把拖动后的窗口位置记下来
                    if (self instanceof View && arg instanceof MotionEvent) {
                        Bar.afterTouch((View) self, (MotionEvent) arg);
                    }
                } catch (Throwable t) {
                    m.log(Log.ERROR, TAG, "touch after failed", t);
                }
                return result;
            });
            m.log(Log.INFO, TAG, "hooked FloatingHwInfoView.onTouchEvent");
        } catch (Throwable t) {
            m.log(Log.ERROR, TAG, "hook FloatingHwInfoView.onTouchEvent failed", t);
        }
    }
}
