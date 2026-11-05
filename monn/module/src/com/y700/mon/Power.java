package com.y700.mon;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 功耗采集。
 *
 * 参考 topmonitor 的算法（V×I，充电时 输入-入电池），但这台机器上模块跑在
 * com.zui.game.service（platform_app）里，没有 root，实测：
 *   /sys/class/power_supply/battery/uevent  -> EACCES
 *   /sys/class/power_supply/usb/uevent      -> EACCES
 * 所以 sysfs 只能当「万一哪天放行」的快路径，真正能用的是框架侧：
 *   CURRENT_NOW    µA（0 表示没电流；MIN_VALUE 表示 HAL 不支持）
 *   CHARGE_COUNTER µAh（电量计，靠差分算平均电流）
 *
 *   1. sysfs battery/uevent（可用时最准，能拿到 POWER_NOW 和 STATUS）
 *   2. BatteryManager.CURRENT_NOW × 电压（瞬时值）
 *   3. CHARGE_COUNTER 差分 / Δt × 电压（滑动 6s 窗口，CURRENT_NOW 一直是 0 时兜底）
 *
 * 电流方向不看符号看状态：这颗 PMIC 放电也报正数，所以一律取绝对值；
 * 插电时量到的是「进电池的功率」，拔电时就是整机功率（游戏场景要的就是这个）。
 *
 * 调试：settings put system y700_mon_pwr_debug 1 后，每次采样把各层原始读数
 * 覆盖写进 /sdcard/Android/data/com.zui.game.service/files/pwr.txt。
 */
final class Power {
    private static final String TAG = MainHook.TAG;

    private static final String NODE_BAT = "/sys/class/power_supply/battery/uevent";
    private static final String NODE_USB = "/sys/class/power_supply/usb/uevent";

    static final String KEY_DEBUG = "y700_mon_pwr_debug";

    /** 采样窗口：gpubusy/功耗节点 1s 一采足够，采样线程正好也是 1s。 */
    private static final long SAMPLE_MS = 1000L;
    /** sysfs 被拒后 60s 内不再重试，免得每秒抛一次异常。 */
    private static final long SYSFS_RETRY_MS = 60_000L;

    // CURRENT_NOW 不可用时的差分窗口：电量计步进 1000µAh，窗口短了 ±1 步就变成几 W 噪声，
    // 所以拉到 12s、至少 2 个步进才认。
    private static final int HIST = 24;
    private static final long DELTA_WINDOW_MS = 12000L;
    private static final long DELTA_MIN_Q = 2000L;       // µAh，低于这个分辨不出来

    private static final long[] histT = new long[HIST];
    private static final long[] histQ = new long[HIST];
    private static int histCount;
    private static int histHead;                          // 下一个写入位置

    private static long lastAt;
    /** 只由采样线程写，主线程读。 */
    private static volatile String lastText = "--";
    /**
     * 电量百分比（"100" / "87"），同样只由采样线程写、主线程读。
     *
     * 为什么自己算：宿主的 batteryValueView 只在系统设置 `status_bar_show_battery_percent`
     * 打开时才 setText（反编译 showBatteryBg 确认，那个分支整体被开关包着），
     * 开关关掉后宿主重启一次就永远是空串，条子上只能显示 "--"（2026-11-06 实测）。
     * 这里直接从 sticky ACTION_BATTERY_CHANGED 取 EXTRA_LEVEL/EXTRA_SCALE，与那个开关无关。
     */
    private static volatile String levelText = "--";
    private static String usedSource = "?";
    private static boolean firstLog = true;

    private static long sysfsNextTry;
    private static boolean sysfsOk;
    private static int lastPlugged = -99;

    /** 调试落盘节流与时间戳（只在 maybeDump 里用）。 */
    private static long lastDumpAt;
    private static final SimpleDateFormat TIME = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private Power() {
    }

    /**
     * 采一帧，结果缓存到 {@link #text()}。只由 Sampler（后台线程，1s）调用；
     * 内部的 SAMPLE_MS 节流是兜底，防止别处误调把采样窗口压短。
     */
    static void sample(Context ctx) {
        long now = SystemClock.elapsedRealtime();
        if (lastAt != 0 && now - lastAt < SAMPLE_MS) return;
        lastAt = now;

        Intent sticky = null;
        try {
            sticky = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        } catch (Throwable t) {
            Log.w(TAG, "battery sticky failed", t);
        }
        updateLevel(sticky);              // 电量百分比单独一步，和功耗计算解耦

        String text;
        String diag;
        try {
            StringBuilder sb = new StringBuilder();
            text = compute(ctx, sticky, sb, now);
            diag = sb.toString();
        } catch (Throwable t) {
            Log.w(TAG, "power sample failed", t);
            text = lastText;
            diag = "exception: " + t;
        }
        lastText = text;
        maybeDump(ctx, diag, text);
    }

    /**
     * 从 sticky ACTION_BATTERY_CHANGED 取百分比，只写 {@link #levelText}。
     * 单独一个方法是为了让 compute() 保持"只算功耗文本"的语义（0.4.6 拆分）。
     */
    private static void updateLevel(Intent sticky) {
        if (sticky == null) return;
        int level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level < 0 || scale <= 0) return;
        levelText = String.valueOf(Math.min(100, level * 100 / scale));
    }

    /** 最近一次采样出来的文本（形如 "8.4W"）；没采过就是 "--"。纯缓存读，任意线程可用。 */
    static String text() {
        return lastText;
    }

    /** 最近一次读到的电量百分比（不含 %，与宿主同格式）；读不到是 "--"。 */
    static String levelText() {
        return levelText;
    }

    private static String compute(Context ctx, Intent sticky, StringBuilder diag, long now) {
        int ua = Integer.MIN_VALUE;
        int mv = 0;
        int counter = Integer.MIN_VALUE;
        int status = -1;
        int plugged = 0;
        try {
            BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                ua = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                counter = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
            }
            if (sticky != null) {
                mv = sticky.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
                status = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                plugged = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            }
        } catch (Throwable t) {
            diag.append("bm err: ").append(t).append('\n');
        }
        diag.append("bm ua=").append(ua).append(" mv=").append(mv)
                .append(" counter=").append(counter)
                .append(" status=").append(status).append(" plugged=").append(plugged).append('\n');

        if (counter != Integer.MIN_VALUE && counter > 0) pushHist(now, counter);
        if (plugged != lastPlugged) {
            // 插拔瞬间清空差分历史，免得把「插着时的静止段」和「拔掉后的放电段」平均到一起
            lastPlugged = plugged;
            histCount = 0;
            histHead = 0;
        }

        // 插着电但没在充电（满电 / 旁路充电）：电池不出力，电池侧功耗就是 0。
        // 此时绝对不能跑电量计差分——它有 1000µAh 的量化台阶，±1 步就能凭空造出 2~3W。
        boolean batteryIdle = plugged != 0 && status != BatteryManager.BATTERY_STATUS_CHARGING;

        // 1) sysfs（一般被 SELinux 拒，放行时最准）
        long mw = -1;
        if (sysfsOk || now >= sysfsNextTry) {
            Node bat = readNode(NODE_BAT);
            Node usb = readNode(NODE_USB);
            sysfsOk = bat.valid;
            if (!sysfsOk) sysfsNextTry = now + SYSFS_RETRY_MS;
            diag.append("bat ").append(bat.describe()).append('\n');
            diag.append("usb ").append(usb.describe()).append('\n');
            if (bat.valid) {
                long inMw = (usb.valid && usb.online > 0 && usb.voltageUv > 0 && usb.currentUa > 0)
                        ? usb.voltageUv * usb.currentUa / 1_000_000_000L   // µV×µA/1e9 = mW
                        : 0;
                long batMw = bat.powerUw != 0
                        ? Math.abs(bat.powerUw) / 1000
                        : (bat.voltageUv > 0 && bat.currentUa != 0
                        ? Math.abs(bat.voltageUv * bat.currentUa) / 1_000_000_000L
                        : 0);
                boolean charging = "Charging".equals(bat.status) || "Full".equals(bat.status);
                mw = (charging && inMw > 0) ? Math.max(0, inMw - batMw) : inMw + batMw;
                usedSource = (usb.valid && usb.online > 0) ? "sysfs bat+usb" : "sysfs bat";
            }
        }

        // 2) CURRENT_NOW 瞬时值
        if (mw < 0 && ua != Integer.MIN_VALUE && ua != 0 && mv > 0) {
            mw = Math.abs((long) mv * ua) / 1_000_000L;                  // mV×µA/1e6 = mW
            usedSource = "current_now";
        }

        // 3) 电量计差分：只在**纯电池供电**（完全没插电）时用。
        //    插电充电中 counter 在涨，差分算出来的是充电功率，会被当成整机功耗；
        //    插电非充电（满电/旁路）电池不出力，正解是 0.0W（走下面的 batteryIdle 分支）。
        if (mw < 0 && plugged == 0) {
            long delta = deltaMw(mv, now, diag);
            if (delta > 0) {
                mw = delta;
                usedSource = "charge_counter";
            }
        }

        // 4) 电池侧确认没有电流：0.0W 是有效读数，不能显示成 "--"
        if (mw < 0 && mv > 0) {
            mw = 0;
            usedSource = batteryIdle ? "plugged idle" : "no current";
        }

        if (firstLog) {
            firstLog = false;
            Log.i(TAG, "power src=" + usedSource + " mw=" + mw + " api=" + Build.VERSION.SDK_INT);
        }
        diag.append("src=").append(usedSource).append(" mw=").append(mw).append('\n');
        if (mw < 0) return "--";
        return fmt(mw);
    }

    // ---------------------------------------------------------------- 电量计差分

    private static void pushHist(long t, long q) {
        histT[histHead] = t;
        histQ[histHead] = q;
        histHead = (histHead + 1) % HIST;
        if (histCount < HIST) histCount++;
    }

    /**
     * 用窗口两端的电量计差值反推平均功耗。
     * P(mW) = V(mV) × ΔQ(µAh) × 3.6 / Δt(ms)
     * 校验：4400mV、6s 掉 5555µAh(=5.5mAh) → 4400×5555×3.6/6000 ≈ 10.9W ✓
     */
    private static long deltaMw(int mv, long now, StringBuilder diag) {
        if (mv <= 0 || histCount < 2) return 0;
        long qNow = histQ[(histHead - 1 + HIST) % HIST];
        long bestT = -1;
        long bestQ = 0;
        for (int i = 0; i < histCount; i++) {
            int idx = (histHead - 1 - i + 2 * HIST) % HIST;
            long dt = now - histT[idx];
            if (dt >= DELTA_WINDOW_MS) {
                bestT = histT[idx];
                bestQ = histQ[idx];
                break;
            }
        }
        if (bestT < 0) {
            diag.append("delta: window not ready (n=").append(histCount).append(")\n");
            return 0;
        }
        long dt = now - bestT;
        long dq = qNow - bestQ;
        diag.append("delta: dq=").append(dq).append(" dt=").append(dt).append('\n');
        if (Math.abs(dq) < DELTA_MIN_Q || dt <= 0) return 0;
        long mw = (long) (mv * (Math.abs(dq) * 3.6) / dt);
        return mw;
    }

    // ---------------------------------------------------------------- sysfs

    private static final class Node {
        boolean valid;
        String err;
        long voltageUv;
        long currentUa;
        long powerUw;
        int online = -1;
        String status;

        String describe() {
            if (!valid) return "INVALID (" + err + ")";
            return "V=" + voltageUv + " I=" + currentUa + " P=" + powerUw
                    + " online=" + online + " status=" + status;
        }
    }

    private static Node readNode(String path) {
        Node n = new Node();
        try (BufferedReader r = new BufferedReader(new FileReader(path), 512)) {
            String line;
            while ((line = r.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq);
                String v = line.substring(eq + 1).trim();
                switch (k) {
                    case "POWER_SUPPLY_VOLTAGE_NOW":
                        n.voltageUv = num(v);
                        break;
                    case "POWER_SUPPLY_CURRENT_NOW":
                        n.currentUa = num(v);
                        break;
                    case "POWER_SUPPLY_POWER_NOW":
                        n.powerUw = num(v);
                        break;
                    case "POWER_SUPPLY_ONLINE":
                        n.online = (int) num(v);
                        break;
                    case "POWER_SUPPLY_STATUS":
                        n.status = v;
                        break;
                    default:
                        break;
                }
            }
            n.valid = true;
        } catch (Throwable t) {
            n.err = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        return n;
    }

    private static long num(String s) {
        try {
            return Long.parseLong(s);
        } catch (Throwable t) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- 调试落盘

    private static void maybeDump(Context ctx, String body, String text) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastDumpAt < 3000L) return;
        lastDumpAt = now;
        try {
            if (!"1".equals(Settings.System.getString(ctx.getContentResolver(), KEY_DEBUG))) return;
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) return;
            FileWriter w = new FileWriter(new File(dir, "pwr.txt"), false);
            try {
                w.write(usedSource + " -> " + text + "\n" + body);
            } finally {
                w.close();
            }
            appendLog(dir, text, body);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 追加式日志：pwr.txt 只留最新一帧，拔插一次就被覆盖，事后没法复盘「拔电时 ua 到底给了什么」。
     * 这里额外按行追加，超过 64KB 就截断重来，够存半小时。首个字段是 src，
     * 一眼能看出读数到底走的 current_now 还是 charge_counter。
     */
    private static void appendLog(File dir, String text, String body) {
        try {
            File f = new File(dir, "pwr_log.txt");
            if (f.length() > 64 * 1024) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
            String head = body.replace('\n', ' ');
            String line = TIME.format(new Date()) + " " + usedSource + " " + text + " | " + head + "\n";
            FileWriter w = new FileWriter(f, true);
            try {
                w.write(line);
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- 格式

    /**
     * 只用 W 一种形态，固定一位小数：921mW → "0.9W"，6.2W → "6.2W"，12.3W → "12.3W"。
     * 2026-11-05 24:0x 按需求去掉 mW 形态（原来 &lt;1W 会显示 "133mW"，宽且和别项不统一）。
     * 这样 pwr 的槽位只要按 "88.8W" 这种 5 字符样本开，读数变短时留白更少。
     */
    private static String fmt(long mw) {
        if (mw <= 0) return "0.0W";
        return String.format(Locale.US, "%.1fW", mw / 1000.0);
    }
}
