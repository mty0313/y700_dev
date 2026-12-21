package com.y700.mon;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 宿主没提供、只能自采的几个指标。全部走 sysfs，且在模块进程（platform_app 域）实测可读。
 *
 * 1. GPU 占用率：/sys/class/kgsl/kgsl-3d0/gpubusy -> "busy total"
 *    这个节点**读后清零**，两次读数之间的累计量就是窗口值，所以：
 *      - 不能拿两次读数的差值再相减（第一次实现就栽在这，busy 反而变小）
 *      - 单次读出来直接算 busy/total 就是这段时间的占用率
 *      - total=0 表示这一窗口里 GPU 完全没上电（休眠），按 0% 处理
 *    因为读一次就清零，采样太密窗口就太小会乱跳，这里统一 1s 一采、其余时间返回缓存。
 *
 * 2. 结温：/sys/class/thermal/thermal_zoneN/temp（毫摄氏度）
 *    zone 的 type 是稳定的（cpu-1-1-1 / cpullc-0-0 / gpuss-0 ...），所以开局扫一次，
 *    把属于 CPU / GPU 的目录名分别记下来，之后只读这几个，避免每秒遍历 100+ 个 zone。
 *    CPU 取所有 cpu-* 与 cpullc-* 的最大值（"最热核"），GPU 取所有 gpuss-* 的最大值。
 *
 * 注意：宿主那条「温度」是机身温度（user_temp ≈ 30℃），和这里的结温不是一回事。
 *
 * 线程模型（v0.2）：sample() 只由 Sampler 在后台线程 1s 调一次，
 * gpuPercent()/cpuTemp()/gpuTemp() 是纯缓存读，主线程随时可以拿，不再触发 IO。
 */
final class Metrics {
    private static final String KGSL_BUSY = "/sys/class/kgsl/kgsl-3d0/gpubusy";
    private static final String THERMAL = "/sys/class/thermal";

    /** 只由采样线程写，主线程读；volatile 保证可见性（最坏显示晚一帧）。 */
    private static volatile String gpuPctText = "--";
    /** 最近一次 gpubusy 采样 total<=0（GPU 休眠，或 pwrscale 被关后停止更新）。 */
    static volatile boolean gpuTotalZero;
    private static volatile String cpuTempText = "--";
    private static volatile String gpuTempText = "--";

    /** 目录名（thermal_zoneN），建一次索引后复用；只由采样线程写。 */
    private static boolean zonesReady;
    private static List<String> cpuZones;
    private static List<String> gpuZones;

    private Metrics() {
    }

    static String gpuPercent() {
        return gpuPctText;
    }

    static String cpuTemp() {
        return cpuTempText;
    }

    static String gpuTemp() {
        return gpuTempText;
    }

    // ---------------------------------------------------------------- 采样

    /** 只由 Sampler（后台线程，1s）调用。 */
    static synchronized void sample() {
        try {
            gpuPctText = readGpuPercent();
        } catch (Throwable ignored) {
            gpuPctText = "--";
        }
        try {
            ensureZones();
            cpuTempText = fmtTemp(maxTemp(cpuZones));
            gpuTempText = fmtTemp(maxTemp(gpuZones));
        } catch (Throwable ignored) {
            cpuTempText = "--";
            gpuTempText = "--";
        }
    }

    private static String readGpuPercent() {
        gpuTotalZero = false;
        try (BufferedReader r = new BufferedReader(new FileReader(KGSL_BUSY), 64)) {
            String line = r.readLine();
            if (line == null) return "--";
            String[] f = line.trim().split("\\s+");
            if (f.length < 2) return "--";
            long busy = Long.parseLong(f[0]);
            long total = Long.parseLong(f[1]);
            if (total <= 0) { gpuTotalZero = true; return "0%"; }  // GPU 休眠/统计被关
            if (busy < 0 || busy > total) return "--";
            int pct = (int) Math.round(100.0 * busy / total);
            return Math.min(100, Math.max(0, pct)) + "%";
        } catch (Throwable t) {
            gpuTotalZero = false;
            return "--";
        }
    }

    /**
     * 建索引。zone 目录结构是稳定的，正常只跑一次；**拿不到结果就不置位**，下一秒重试——
     * 代价只是一次失败的 list()，换来权限恢复后自愈，而不是永久 "--"。
     *
     * 「拿不到」有三种形态，都必须挡住，缺一个就会把索引锁死在空表上：
     *   1. list() 抛异常；
     *   2. list() 返回 null（目录不可读，权限暂拒时就是这样）；
     *   3. 列得出目录，但一个 type 都读不出来（同样是权限，只是失败点后移）。
     */
    private static void ensureZones() {
        if (zonesReady) return;
        String[] names;
        try {
            names = new File(THERMAL).list();
        } catch (Throwable t) {
            return;                                  // 形态 1：下一秒重试
        }
        if (names == null) return;                   // 形态 2：下一秒重试
        List<String> cpu = new ArrayList<>();
        List<String> gpu = new ArrayList<>();
        for (String n : names) {
            if (!n.startsWith("thermal_zone")) continue;
            String type = readLine(THERMAL + "/" + n + "/type");
            if (type == null) continue;
            if (isCpuZone(type)) cpu.add(n);
            else if (type.startsWith("gpuss-")) gpu.add(n);
        }
        if (cpu.isEmpty() && gpu.isEmpty()) return;   // 形态 3：下一秒重试
        cpuZones = cpu;
        gpuZones = gpu;
        zonesReady = true;                           // 两张表都赋完值才算就绪
    }

    /** cpu-0-0-0 / cpu-1-1-1 / cpullc-0-0；排除 cpu-hw-trip-* 这类报警阈值 */
    private static boolean isCpuZone(String type) {
        if (type.startsWith("cpullc-")) return true;
        if (!type.startsWith("cpu-")) return false;
        int digits = 0;
        for (int i = 4; i < type.length(); i++) {
            char c = type.charAt(i);
            if (c >= '0' && c <= '9') digits++;
            else if (c != '-') return false;
        }
        return digits > 0;
    }

    private static long maxTemp(List<String> zoneDirs) {
        if (zoneDirs == null) return -1;
        long max = -1;
        for (String z : zoneDirs) {
            long v = parseLong(readLine(THERMAL + "/" + z + "/temp"));
            if (v > max) max = v;
        }
        return max;
    }

    /**
     * thermal 节点是毫摄氏度：36600 -> 36.6°C
     *
     * 用 "°C"（拉丁度数符号 + C）而不是单字符 "℃"（U+2103）：Roboto 没有 U+2103，
     * 会回退到 Noto CJK，把这一行的 ascent 撑大 → TextView 变高 → 居中后拉丁数字下沉 2px，
     * 和旁边的 "342MHz" 底边对不齐。见 Bar.format()。
     */
    private static String fmtTemp(long milli) {
        if (milli <= 0) return "--";
        double c = milli >= 1000 ? milli / 1000.0 : milli;
        return String.format(Locale.US, "%.1f°C", c);
    }

    // ---------------------------------------------------------------- IO

    private static String readLine(String path) {
        try (BufferedReader r = new BufferedReader(new FileReader(path), 64)) {
            String s = r.readLine();
            return s == null ? null : s.trim();
        } catch (Throwable t) {
            return null;
        }
    }

    private static long parseLong(String s) {
        if (s == null) return -1;
        try {
            return Long.parseLong(s);
        } catch (Throwable t) {
            return -1;
        }
    }
}
