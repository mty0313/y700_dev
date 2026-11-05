package com.y700.mon;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 一次性探测：在模块进程（com.zui.game.service，uid 10161 / platform_app）里验证
 * CPU 使用率、GPU 使用率、结温 这三类数据到底能不能读、能不能算。
 *
 * 结论会写进 files/probe.txt。触发：settings put system y700_mon_probe 1 后进一次游戏。
 */
final class Probe {
    private static final String TAG = MainHook.TAG;
    static final String KEY = "y700_mon_probe";
    private static volatile boolean done;

    private static final String KGSL = "/sys/class/kgsl/kgsl-3d0";

    private Probe() {
    }

    static void maybeRun(Context ctx) {
        if (done || ctx == null) return;
        try {
            if (!"1".equals(Settings.System.getString(ctx.getContentResolver(), KEY))) return;
        } catch (Throwable t) {
            return;
        }
        done = true;
        new Thread(() -> {
            String text;
            try {
                text = collect(ctx.getApplicationContext());
            } catch (Throwable t) {
                text = "probe failed: " + t;
            }
            try {
                File dir = ctx.getExternalFilesDir(null);
                if (dir != null) {
                    FileWriter w = new FileWriter(new File(dir, "probe.txt"), false);
                    try {
                        w.write(text);
                    } finally {
                        w.close();
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "probe write failed", t);
            }
        }, "y700mon-probe").start();
    }

    /** 诊断开关是否打开（只读一次 Settings，调用方别在 tick 里高频问）。 */
    static boolean isOn(Context ctx) {
        if (ctx == null) return false;
        try {
            return "1".equals(Settings.System.getString(ctx.getContentResolver(), KEY));
        } catch (Throwable t) {
            return false;
        }
    }

    private static String collect(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("uid=").append(android.os.Process.myUid()).append('\n');

        // ---------------- 宿主图标能不能拿到 ----------------
        sb.append("\n### 宿主 drawable（原 bar 的图标）\n");
        String[] names = {
                "ic_floating_hw_cpu", "ic_floating_hw_fps", "ic_floating_hw_gpu",
                "ic_floating_hw_temp", "ic_charging_transparent",
        };
        // 从 res_dump.txt 查到的固定 id（宿主 2.3.0.4966）
        int[] ids = {0x7f0802bc, 0x7f0802bd, 0x7f0802be, 0x7f0802bf, 0x7f080279};
        for (int i = 0; i < names.length; i++) {
            sb.append(String.format(Locale.US, "%-24s ", names[i]));
            int byName = ctx.getResources().getIdentifier(names[i], "drawable", ctx.getPackageName());
            sb.append("idByName=0x").append(Integer.toHexString(byName)).append(' ');
            int use = byName != 0 ? byName : ids[i];
            try {
                android.graphics.drawable.Drawable d = ctx.getDrawable(use);
                if (d == null) {
                    sb.append("-> null\n");
                } else {
                    sb.append("-> ").append(d.getClass().getSimpleName())
                            .append(' ').append(d.getIntrinsicWidth()).append('x').append(d.getIntrinsicHeight())
                            .append(" dp=").append(d.getIntrinsicWidth() * 160
                                    / ctx.getResources().getDisplayMetrics().densityDpi)
                            .append('\n');
                }
            } catch (Throwable t) {
                sb.append("-> ERR ").append(t.getClass().getSimpleName()).append('\n');
            }
        }
        sb.append("densityDpi=").append(ctx.getResources().getDisplayMetrics().densityDpi).append('\n');

        // ---------------- CPU 使用率 ----------------
        sb.append("\n### CPU 使用率: /proc/stat\n");
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/stat"), 256)) {
            sb.append("OK ").append(r.readLine()).append('\n');
        } catch (Throwable t) {
            sb.append("ERR ").append(t).append('\n');
        }
        sb.append("canRead(/proc/stat) = ").append(new File("/proc/stat").canRead()).append('\n');

        sb.append("\n### CPU 负载代理: cpufreq/stats/time_in_state（两次采样）\n");
        long[] t0a = timeInState("/sys/devices/system/cpu/cpu0/cpufreq/stats/time_in_state");
        long[] t7a = timeInState("/sys/devices/system/cpu/cpu7/cpufreq/stats/time_in_state");
        long s0 = SystemClock.elapsedRealtime();
        sleep(1500);
        long s1 = SystemClock.elapsedRealtime();
        long[] t0b = timeInState("/sys/devices/system/cpu/cpu0/cpufreq/stats/time_in_state");
        long[] t7b = timeInState("/sys/devices/system/cpu/cpu7/cpufreq/stats/time_in_state");
        long dt = s1 - s0;
        sb.append("窗口 ").append(dt).append("ms\n");
        sb.append("cpu0 平均频率 = ").append(avgFreq(t0a, t0b)).append("  | 分布前3: ")
                .append(dist(t0a, t0b)).append('\n');
        sb.append("cpu7 平均频率 = ").append(avgFreq(t7a, t7b)).append("  | 分布前3: ")
                .append(dist(t7a, t7b)).append('\n');

        // ---------------- GPU 使用率 ----------------
        sb.append("\n### GPU 使用率: kgsl gpubusy（两次采样）\n");
        String g0 = readOne(KGSL + "/gpubusy");
        sleep(1500);
        String g1 = readOne(KGSL + "/gpubusy");
        sb.append("gpubusy#1 = ").append(g0).append('\n');
        sb.append("gpubusy#2 = ").append(g1).append('\n');
        sb.append("GPU% = ").append(busyPct(g0, g1)).append('\n');
        sb.append("gpu_model = ").append(readOne(KGSL + "/gpu_model")).append('\n');

        // ---------------- 结温 ----------------
        sb.append("\n### 结温: 关注的 thermal zone\n");
        String[][] want = {
                {"cpu-1-1-1", "CPU 大核"},
                {"cpu-0-0-0", "CPU 小核"},
                {"cpullc-0-0", "CPU LLC"},
                {"gpuss-0", "GPU"},
                {"gpuss-5", "GPU"},
                {"ddr", "DDR"},
                {"ap-therm", "AP"},
                {"qmx-0-0", "Modem"},
                {"video", "Video"},
                {"user_temp", "机身(用户)"},
                {"battery", "电池"},
        };
        Map<String, String> byType = zoneIndex();
        for (String[] w : want) {
            String zone = byType.get(w[0]);
            sb.append(String.format(Locale.US, "%-12s %-8s ", w[0], w[1]));
            if (zone == null) {
                sb.append("zone not found\n");
            } else {
                String t = readOne("/sys/class/thermal/" + zone + "/temp");
                long v = num(t);
                sb.append(zone).append(" temp=").append(t)
                        .append("  = ").append(v > 1000 ? v / 1000.0 + "℃" : "?").append('\n');
            }
        }

        sb.append("\n### CPU 瞬时频率\n");
        for (int i = 0; i < 8; i++) {
            sb.append("cpu").append(i).append(" = ")
                    .append(readOne("/sys/devices/system/cpu/cpu" + i + "/cpufreq/scaling_cur_freq")).append('\n');
        }
        sb.append("max = ").append(readOne("/sys/devices/system/cpu/cpu7/cpufreq/cpuinfo_max_freq")).append('\n');

        sb.append("\n### zone 总数 = ").append(byType.size()).append('\n');
        return sb.toString();
    }

    // ---------------------------------------------------------------- 计算

    /**
     * ⚠️ 此差分算法对本机 gpubusy 已证伪，输出不可作为依据（留档仅为解释当初为什么改）：
     * gpubusy 读后清零，单次读数的 busy/total 就已经是这一窗口的占用率（见 Metrics 类注释），
     * 再拿两帧差值相除得到的不是占用率。生产代码走 Metrics.readGpuPercent() 的单次读法。
     */
    private static String busyPct(String a, String b) {
        try {
            String[] p = a.trim().split("\\s+");
            String[] q = b.trim().split("\\s+");
            long db = Long.parseLong(q[0]) - Long.parseLong(p[0]);
            long dt = Long.parseLong(q[1]) - Long.parseLong(p[1]);
            if (dt <= 0) return "n/a";
            return String.format(Locale.US, "%.1f%%  (Δbusy=%d Δtotal=%d)", 100.0 * db / dt, db, dt);
        } catch (Throwable t) {
            return "n/a (" + t + ")";
        }
    }

    private static long[] timeInState(String path) {
        List<Long> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new FileReader(path), 512)) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] f = line.trim().split("\\s+");
                if (f.length < 2) continue;
                out.add(Long.parseLong(f[0]));     // freq
                out.add(Long.parseLong(f[1]));     // time
            }
        } catch (Throwable t) {
            return null;
        }
        long[] arr = new long[out.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = out.get(i);
        return arr;
    }

    private static String avgFreq(long[] a, long[] b) {
        if (a == null || b == null || a.length != b.length) return "n/a";
        double sumT = 0, sumFT = 0;
        for (int i = 0; i + 1 < a.length; i += 2) {
            long dt = b[i + 1] - a[i + 1];
            if (dt <= 0) continue;
            sumT += dt;
            sumFT += (double) a[i] * dt;
        }
        if (sumT <= 0) return "n/a";
        return String.format(Locale.US, "%.0f MHz", sumFT / sumT / 1000.0);
    }

    private static String dist(long[] a, long[] b) {
        if (a == null || b == null || a.length != b.length) return "n/a";
        Map<Long, Long> m = new LinkedHashMap<>();
        long total = 0;
        for (int i = 0; i + 1 < a.length; i += 2) {
            long dt = b[i + 1] - a[i + 1];
            if (dt <= 0) continue;
            m.put(a[i], dt);
            total += dt;
        }
        if (total <= 0) return "n/a";
        List<Map.Entry<Long, Long>> list = new ArrayList<>(m.entrySet());
        list.sort((x, y) -> Long.compare(y.getValue(), x.getValue()));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(3, list.size()); i++) {
            if (i > 0) sb.append(", ");
            sb.append(list.get(i).getKey() / 1000).append("MHz ")
                    .append(String.format(Locale.US, "%.0f%%", 100.0 * list.get(i).getValue() / total));
        }
        return sb.toString();
    }

    /** thermal_zoneN/type -> thermal_zoneN */
    private static Map<String, String> zoneIndex() {
        Map<String, String> m = new LinkedHashMap<>();
        String[] names = new File("/sys/class/thermal").list();
        if (names == null) return m;
        for (String n : names) {
            if (!n.startsWith("thermal_zone")) continue;
            String type = readOne("/sys/class/thermal/" + n + "/type");
            if (!"-".equals(type) && !type.startsWith("ERR")) m.put(type, n);
        }
        return m;
    }

    // ---------------------------------------------------------------- IO

    private static String readOne(String path) {
        try (BufferedReader r = new BufferedReader(new FileReader(path), 128)) {
            String s = r.readLine();
            return s == null ? "-" : s.trim();
        } catch (Throwable t) {
            return "ERR:" + t.getClass().getSimpleName();
        }
    }

    private static long num(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void sleep(long ms) {
        long end = SystemClock.elapsedRealtime() + ms;
        while (SystemClock.elapsedRealtime() < end) {
            try {
                Thread.sleep(50);
            } catch (Throwable ignored) {
                return;
            }
        }
    }
}
