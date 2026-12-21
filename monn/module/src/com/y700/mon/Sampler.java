package com.y700.mon;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;

/**
 * 后台采样线程。
 *
 * v0.1 的采集全在主线程 ticker 里做：读 sysfs 温度（100+ 个 zone 目录）、读 gpubusy、
 * BatteryManager binder、每 3s 一次 debug 开关的 Settings 查询，全压在主 looper 上，
 * 一次卡顿就是游戏掉帧。v0.2 把采集整体挪到自己的 HandlerThread：
 *
 *   main looper（UI）                     y700mon-sample（1s）
 *   ─────────────────────                ────────────────────
 *   ticker 500ms：                        loop 1000ms：
 *     render() ← 只读 volatile 缓存         Metrics.sample()
 *     配置重读（5s）                        Power.sample(ctx)
 *     tick 看门狗                          Power.maybeDump（binder 也在这边）
 *
 * UI 侧只读 Metrics/Power 的 volatile 字段，最坏显示晚一帧（1s 级），可接受。
 */
final class Sampler {
    private static final String TAG = MainHook.TAG;
    private static final long SAMPLE_MS = 1000L;

    /** 同一时刻最多一个采样线程；进程里只有一条监控条会真正渲染。 */
    private static volatile Sampler running;

    private final HandlerThread thread;
    private final Handler handler;
    private final Context ctx;
    private volatile boolean stopped;
    private int zeroStreak;
    private int zeroFixes;
    private long lastFixAt;
    private boolean firstTick = true;

    private Sampler(Context ctx) {
        this.ctx = ctx;
        this.thread = new HandlerThread("y700mon-sample");
        this.thread.start();
        this.handler = new Handler(this.thread.getLooper());
        handler.post(loop);
    }

    static void start(Context ctx) {
        if (ctx == null) return;
        Sampler s = running;
        if (s != null && !s.stopped) return;
        Context app = ctx.getApplicationContext();
        running = new Sampler(app != null ? app : ctx);
        Log.i(TAG, "sampler start");
    }

    static void stop() {
        Sampler s = running;
        running = null;
        if (s != null) s.quit();
    }

    private void quit() {
        stopped = true;
        handler.removeCallbacksAndMessages(null);
        thread.quitSafely();
        Log.i(TAG, "sampler stop");
    }

    private final Runnable loop = new Runnable() {
        @Override
        public void run() {
            if (stopped) return;
            long t0 = SystemClock.uptimeMillis();
            try {
                Metrics.sample();
                Power.sample(ctx);
            } catch (Throwable t) {
                Log.w(TAG, "sample failed", t);
            }
            try {
                boolean zero = Metrics.gpuTotalZero;
                if (zero) {
                    zeroStreak++;
                } else {
                    zeroStreak = 0;
                    zeroFixes = 0;              // GPU 活跃过，重新武装
                }
                long now = SystemClock.uptimeMillis();
                boolean zeroRetry = zero && zeroStreak >= 2 && zeroFixes < 3
                        && now - lastFixAt >= 3000L;
                if (firstTick || zeroRetry) {
                    firstTick = false;
                    if (zeroRetry) zeroFixes++;
                    lastFixAt = now;
                    KgslFix.enable(ctx);
                }
            } catch (Throwable t) {
                Log.w(TAG, "kgsl fix failed", t);
            }
            long cost = SystemClock.uptimeMillis() - t0;
            if (cost > 500) Log.w(TAG, "sample slow: " + cost + "ms");
            if (!stopped) handler.postDelayed(this, SAMPLE_MS);
        }
    };
}
