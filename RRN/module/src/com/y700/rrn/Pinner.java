package com.y700.rrn;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

/**
 * 进游戏后延迟重钉。只作用于 com.zui.game.service 进程，不需要 com.zui.pp 作用域。
 *
 * 依据（y700gen5rr 实测）：ZuiPP 的 GameExplore 兜底在进游戏 3~6 秒后投 165，
 * 而手动写 Settings.System.peak_refresh_rate 之后 ZuiPP 不会回改，直到退出游戏。
 * 所以在兜底之后再写一次，就能把面板峰值钉住。
 *
 * ZUXOS 2.0.12.088 实测：7s / 12s 两枪能压住 165，40 秒内未回改。
 */
final class Pinner {
    private static final int[] DELAYS_MS = {7000, 12000};
    private static Handler sHandler;

    private Pinner() {
    }

    static void schedule(Context c, String pkg) {
        if (c == null || pkg == null || pkg.isEmpty()) {
            return;
        }
        cancel();
        final Context app = c.getApplicationContext();
        for (int delay : DELAYS_MS) {
            handler().postDelayed(() -> pin(app, pkg), delay);
        }
    }

    static void cancel() {
        if (sHandler != null) {
            sHandler.removeCallbacksAndMessages(null);
        }
    }

    private static void pin(Context c, String pkg) {
        try {
            if (!pkg.equals(Ctx.get(c))) {
                return;
            }
            int rate = RateStore.lockedRate(c, pkg);
            if (rate <= 0) {
                return;
            }
            Settings.System.putFloat(c.getContentResolver(), "peak_refresh_rate", rate);
            Log.i(MainHook.TAG, "re-pin " + pkg + " -> " + rate);
        } catch (Throwable t) {
            Log.e(MainHook.TAG, "re-pin failed", t);
        }
    }

    private static Handler handler() {
        if (sHandler == null) {
            sHandler = new Handler(Looper.getMainLooper());
        }
        return sHandler;
    }
}
