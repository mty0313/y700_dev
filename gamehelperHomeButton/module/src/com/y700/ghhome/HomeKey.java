package com.y700.ghhome;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.SystemClock;
import android.view.InputEvent;
import android.view.KeyEvent;

import java.lang.reflect.Method;

/**
 * 「按一下 Home 键」。
 *
 * 宿主 com.zui.game.service 已持有 android.permission.INJECT_EVENTS（实测 granted=true），
 * 所以在本进程里直接把 KeyEvent 塞进 InputManager 即可，等价物理 Home。
 *
 * 降级链：injectInputEvent → startActivity(HOME)。都失败就如实返回 false，
 * 由调用方打日志，不谎报成功。
 */
final class HomeKey {
    /** 连点合并：Home 是幂等动作，400ms 内的重复点击没必要再注入两次。 */
    private static final long DEBOUNCE_MS = 400;

    private static Method sInject;
    private static boolean sLookupDone;
    private static long sLastPress;

    private HomeKey() {
    }

    static boolean press(Context ctx) {
        if (ctx == null) {
            return false;
        }
        long now = SystemClock.uptimeMillis();
        if (sLastPress != 0 && now - sLastPress < DEBOUNCE_MS) {
            return true;
        }
        sLastPress = now;
        return inject(ctx, now) || fallback(ctx);
    }

    private static boolean inject(Context ctx, long now) {
        Method m = injectMethod();
        if (m == null) {
            return false;
        }
        InputManager im = (InputManager) ctx.getSystemService(Context.INPUT_SERVICE);
        if (im == null) {
            return false;
        }
        try {
            KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HOME, 0);
            KeyEvent up = new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_HOME, 0);
            boolean downOk = Boolean.TRUE.equals(m.invoke(im, down, 0));
            boolean upOk = Boolean.TRUE.equals(m.invoke(im, up, 0));
            Bridge.log("injectInputEvent HOME -> " + downOk + " / " + upOk);
            return downOk && upOk;
        } catch (Throwable t) {
            Bridge.err("注入 HOME 抛异常，走降级", t);
            return false;
        }
    }

    /** 反射只做一次：拿不到就永久走降级，不在每次点击时重试。 */
    private static Method injectMethod() {
        if (sInject == null && !sLookupDone) {
            sLookupDone = true;
            try {
                sInject = InputManager.class.getMethod("injectInputEvent", InputEvent.class, int.class);
            } catch (Throwable t) {
                Bridge.err("找不到 InputManager.injectInputEvent，改走降级", t);
            }
        }
        return sInject;
    }

    /** 降级：直接拉起 Launcher 的 HOME intent（宿主持有 MANAGE_ACTIVITY_TASKS）。 */
    private static boolean fallback(Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_MAIN);
            i.addCategory(android.content.Intent.CATEGORY_HOME);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            Bridge.log("降级：startActivity(HOME)");
            return true;
        } catch (Throwable t) {
            Bridge.err("降级 startActivity(HOME) 也失败", t);
            return false;
        }
    }
}
