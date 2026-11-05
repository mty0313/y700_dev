package com.y700.scc;

import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;

/**
 * 常驻 root 采样通道。
 *
 * 为什么不是「每秒 su -c 一次」：那样每秒都要 fork 一次 su、重新走一遍授权会话，
 * 开销和噪音都落在被观测的对象上。这里只起一个 su，里面跑一个 while 循环，
 * 每秒往 stdout 打一组行，Java 侧逐行解析。
 *
 * 循环里的读文件全部用 sh 内建的 read，不 fork；每条读之前先 [ -r ] 判一次，
 * 因为重定向失败会让非交互 sh 直接退出。
 *
 * 关键的一项：FPS 取自 /sys/class/drm/card0-sde-crtc-0/measured_fps ——
 * 这个节点连 adb shell 都是 Permission denied，必须 root 才读得到。
 */
final class RootChannel {

    interface Sink {
        void onSample(Metrics m);
        void onError(String msg);
    }

    static final class Metrics {
        int cpu = -1;      // %
        int gpu = -1;      // %
        int socC = -1;     // ℃
        int fps = -1;      // 帧/秒
        int batt = -1;     // %
        int cpuMhz = -1;   // 当前最高一档 CPU 频率
        int gpuMhz = -1;   // 当前 GPU 频率
        int battTempC = -1; // 电池温度 ℃
        int tjC = -1;      // CPU 结温 ℃（所有 cpu-N-N-N 里最高的那个）
        long memUsedKb = -1;
        long memTotalKb = -1;
        int pwrMw = -1;    // 整机功率 mW
        String pwrRaw;     // 原始读数，调试日志用
    }

    private static final String SCRIPT = String.join("\n",
            // 拉模式：脚本阻塞在 read 上，等 Java 写一行才开始采一次。
            // 这样没有 sleep 循环 —— 不需要采的时候（熄屏）进程完全睡死，0 唤醒。
            // 温度候选按优先级找：socd 在这台机器上是空节点（恒为 0），
            // 真正有数的是 ap-therm / cpu-0-0-0 / quiet-therm，所以一次取四个让 Java 挑。
            "pick() {",
            "  for z in /sys/class/thermal/thermal_zone*; do",
            "    [ -r \"$z/type\" ] && read t < \"$z/type\"",
            "    if [ \"$t\" = \"$1\" ]; then echo \"$z/temp\"; return; fi",
            "  done",
            "}",
            "Z1=$(pick socd)",
            "Z2=$(pick ap-therm)",
            "Z3=$(pick cpu-0-0-0)",
            "Z4=$(pick quiet-therm)",
            // CPU 结温：把所有 cpu-N-N-N 的 temp 路径在启动时收集好，逐拍只读这几个文件。
            // 必须跳过 cpu-hw-trip-0/1 —— 那是限频触发点，恒为 105000，不是温度读数，
            // 混进来会让结温永远钉在 105℃。
            "CPS=''",
            "for z in /sys/class/thermal/thermal_zone*; do",
            "  [ -r \"$z/type\" ] || continue",
            "  ct=''",
            "  read ct < \"$z/type\"",
            "  case \"$ct\" in",
            "    cpu-hw-trip*) ;;",
            "    cpu-[0-9]*) CPS=\"$CPS $z/temp\" ;;",
            "  esac",
            "done",
            "G=/sys/class/kgsl/kgsl-3d0/gpubusy",
            // GPU 频率：devfreq 是主路径，老内核只有 gpuclk，两个都留
            "GD=/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
            "GK=/sys/class/kgsl/kgsl-3d0/gpuclk",
            // MemTotal 开机后不会变，只读一次
            "mt=0",
            "while read k v r2; do",
            "  case \"$k\" in MemTotal:) mt=$v; break ;; esac",
            "done < /proc/meminfo",
            "while read -r go; do",
            // 第一次采样前把所有 power_supply 节点的 uevent 原样吐一遍（以 # 开头，
            // 解析侧只当日志、不当数据）。各机型的 ucsi 字段名不统一，靠这行看清实际有什么。
            "  if [ -z \"$PSUD\" ]; then",
            "    PSUD=1",
            "    for u in /sys/class/power_supply/*/uevent; do",
            "      [ -r \"$u\" ] || continue",
            "      echo \"#psu $u\"",
            "      while IFS= read -r ln; do echo \"#  $ln\"; done < \"$u\"",
            "    done",
            "  fi",
            "  read tag u n s i w q sq st rest < /proc/stat",
            "  echo \"C $u $n $s $i $w $q $sq $st\"",
            // CPU 频率：每个 policy（簇）一个节点，取最大的那个，也就是「当前最高频」
            "  cf=0",
            "  for f in /sys/devices/system/cpu/cpufreq/policy*/scaling_cur_freq; do",
            "    [ -r $f ] || continue",
            "    read cv < $f",
            "    [ ${cv:-0} -gt $cf ] && cf=$cv",
            "  done",
            "  echo P ${cf:-0}",
            // GPU 频率：devfreq 是主路径，读不到或为 0 再退到老的 gpuclk
            "  gc=0",
            "  if [ -r $GD ]; then read gc < $GD; fi",
            "  if [ ${gc:-0} -le 0 ] && [ -r $GK ]; then read gc < $GK; fi",
            "  echo Q ${gc:-0}",
            "  gb=0; gt=0",
            "  if [ -r $G ]; then read gb gt < $G; fi",
            "  echo \"G ${gb:-0} ${gt:-0}\"",
            "  t1=0; t2=0; t3=0; t4=0",
            "  [ -n \"$Z1\" ] && [ -r \"$Z1\" ] && read t1 < \"$Z1\"",
            "  [ -n \"$Z2\" ] && [ -r \"$Z2\" ] && read t2 < \"$Z2\"",
            "  [ -n \"$Z3\" ] && [ -r \"$Z3\" ] && read t3 < \"$Z3\"",
            "  [ -n \"$Z4\" ] && [ -r \"$Z4\" ] && read t4 < \"$Z4\"",
            "  echo \"T ${t1:-0} ${t2:-0} ${t3:-0} ${t4:-0}\"",
            // CPU 结温取「所有 cpu-N-N-N 里最高的一档」：负载会先在某个核上堆起来，
            // 取平均会把这个尖峰抹掉。全灭/读不到就吐 0，Java 侧当读不到处理。
            "  tj=0",
            "  for f in $CPS; do",
            "    [ -r $f ] || continue",
            "    cj=0",
            "    read cj < $f",
            "    [ ${cj:-0} -gt $tj ] && tj=$cj",
            "  done",
            "  echo \"J ${tj:-0}\"",
            "  ma=0",
            "  while read k v r2; do",
            "    case \"$k\" in MemAvailable:) ma=$v; break ;; esac",
            "  done < /proc/meminfo",
            "  echo \"M $mt $ma\"",
            // 电池温度：power_supply 里是「0.1℃」为单位的整数
            "  bt=0",
            "  if [ -r /sys/class/power_supply/battery/temp ]; then",
            "    read bt < /sys/class/power_supply/battery/temp; fi",
            "  echo D ${bt:-0}",
            "  bc=0",
            "  if [ -r /sys/class/power_supply/battery/capacity ]; then",
            "    read bc < /sys/class/power_supply/battery/capacity; fi",
            "  echo \"B ${bc:-0}\"",
            // 功率：这里只吐原始值（µV / µA / µW），换算交给 Java。
            // 两个来源：battery 的 POWER_NOW（驱动自己算的电池侧功率，放电时为负）
            // 与 usb 的 Vbus×Ibus（插电时整机真正从充电器拿的功率）。
            // 注意别去读 ucsi-* 那两个节点：这台机器上它们是空壳，VOLTAGE_NOW 恒 0。
            "  bv=0; bi=0; bp=0; bch=0",
            "  if [ -r /sys/class/power_supply/battery/uevent ]; then",
            "    while IFS='=' read pk pv; do",
            "      case \"$pk\" in",
            "        POWER_SUPPLY_VOLTAGE_NOW) bv=$pv ;;",
            "        POWER_SUPPLY_CURRENT_NOW) bi=$pv ;;",
            "        POWER_SUPPLY_POWER_NOW) bp=$pv ;;",
            // STATUS 里带空格（\"Not charging\"），所以在这边先折成 0/1 再吐给 Java
            "        POWER_SUPPLY_STATUS) [ \"$pv\" = \"Charging\" ] && bch=1 ;;",
            "      esac",
            "    done < /sys/class/power_supply/battery/uevent",
            "  fi",
            "  uv=0; ui=0; uo=0",
            "  if [ -r /sys/class/power_supply/usb/uevent ]; then",
            "    while IFS='=' read pk pv; do",
            "      case \"$pk\" in",
            "        POWER_SUPPLY_ONLINE) uo=$pv ;;",
            "        POWER_SUPPLY_VOLTAGE_NOW) uv=$pv ;;",
            "        POWER_SUPPLY_CURRENT_NOW) ui=$pv ;;",
            "      esac",
            "    done < /sys/class/power_supply/usb/uevent",
            "  fi",
            "  echo \"W ${bv:-0} ${bi:-0} ${bp:-0} ${uv:-0} ${ui:-0} ${uo:-0} ${bch:-0}\"",
            // 8 个 crtc 各有一个 measured_fps，正在出图的那个才有非零值，全部交给 Java 取最大
            "  fs=''",
            "  for f in /sys/class/drm/card0-sde-crtc-*/measured_fps; do",
            "    [ -r \"$f\" ] || continue",
            "    fv=''",
            "    read fv < \"$f\"",
            "    fs=\"$fs ${fv:-0}\"",
            "  done",
            "  echo \"F${fs:- none}\"",
            "done",
            "");

    private final Sink sink;

    private static final String TAG = "TOP监控";

    private Process process;
    private Thread reader;
    private volatile boolean running;
    private int samples;

    private long lastTotal = -1;
    private long lastIdle = -1;

    RootChannel(Sink sink) {
        this.sink = sink;
    }

    boolean start() {
        String su = Shell.suPath();
        if (su == null) {
            sink.onError("root 未授权：请到 KernelSU 里允许本应用");
            return false;
        }
        try {
            process = new ProcessBuilder(su, "-c", SCRIPT)
                    .redirectErrorStream(true)
                    .start();
        } catch (IOException e) {
            sink.onError("启动 su 失败：" + e.getMessage());
            return false;
        }

        running = true;
        reader = new Thread(this::readLoop, "scc-root");
        reader.setDaemon(true);
        reader.start();
        return true;
    }

    /**
     * 让脚本采一次。写一行空行即可 —— 脚本正阻塞在 read 上。
     *
     * 这是拉模式的关键：不采的时候进程停在 read 上，不耗 CPU、不占时间片；
     * 熄屏时调用方干脆不再 pull，就彻底静默了。
     */
    void pull() {
        Process p = process;
        if (p == null || !running) return;
        try {
            p.getOutputStream().write('\n');
            p.getOutputStream().flush();
        } catch (IOException ignored) {
            // 进程没了，读线程那边会报
        }
    }

    void stop() {
        running = false;
        if (process != null) {
            try {
                process.getOutputStream().close();
            } catch (Exception ignored) {
                // 无所谓
            }
            process.destroyForcibly();
            process = null;
        }
        if (reader != null) {
            reader.interrupt();
            reader = null;
        }
    }

    // ---------------------------------------------------------------- 读

    private void readLoop() {
        // 采样是纯背景活，别跟前台抢 CPU
        android.os.Process.setThreadPriority(
                android.os.Process.THREAD_PRIORITY_BACKGROUND);

        Metrics m = new Metrics();
        boolean gotAny = false;

        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                process.getInputStream()))) {
            String line;
            while (running && (line = r.readLine()) != null) {
                if (line.length() < 2) continue;
                // '#' 开头的行是诊断输出（power_supply 原始 uevent），不进样本
                if (line.charAt(0) == '#') {
                    Log.d(TAG, "diag" + line.substring(1));
                    continue;
                }
                gotAny = true;
                // 一轮顺序固定：C -> P -> Q -> G -> T -> J -> D -> M -> B -> W -> F，
                // 读到 F 就凑齐一条样本
                if (parseLine(line, m)) {
                    // 每 10 秒留一行原始读数，排查用（logcat 只看不落盘）
                    if (++samples % 10 == 1) {
                        Log.d(TAG, "fps raw:" + line.substring(1));
                        Log.d(TAG, "dbg cpuMhz=" + m.cpuMhz + " gpuMhz=" + m.gpuMhz
                                + " battT=" + m.battTempC + " socC=" + m.socC
                                + " tjC=" + m.tjC
                                + " pwr=" + m.pwrMw + "mW [" + m.pwrRaw + "]");
                    }
                    sink.onSample(m);
                    m = new Metrics();
                }
            }
        } catch (Exception ignored) {
            // 进程被杀时会走到这里，下面统一收尾
        }

        if (running) {
            running = false;
            sink.onError(gotAny ? "root 通道已断开" : "root 通道没吐出数据（授权被拒？）");
        }
    }

    /** 返回 true 表示这一行是 F（一轮结束） */
    private boolean parseLine(String line, Metrics m) {
        char tag = line.charAt(0);
        String[] p = line.substring(1).trim().split("\\s+");

        switch (tag) {
            case 'C': {
                if (p.length < 8) return false;
                long total = 0;
                for (int i = 0; i < 8; i++) total += num(p[i], 0);
                long idle = num(p[3], 0) + num(p[4], 0);   // idle + iowait
                boolean first = lastTotal < 0;
                long dTotal = total - lastTotal;
                long dIdle = idle - lastIdle;
                lastTotal = total;
                lastIdle = idle;
                m.cpu = (first || dTotal <= 0) ? -1
                        : (int) Math.max(0, Math.min(100,
                        Math.round((dTotal - dIdle) * 100.0 / dTotal)));
                return false;
            }
            case 'G': {
                if (p.length < 2) return false;
                long busy = num(p[0], 0);
                long elapsed = num(p[1], 0);

                // 这台机器上 gpubusy 不是「开机以来的累计值」，而是**上次读取以来这一窗口**
                // 的 busy/window（连读两次数值会变小，比值稳定）。所以直接相除，
                // 不能做差分 —— 差分出来会是负数或瞎跳到 100%。
                // 窗口内没时间流逝（GPU 睡着，读回 0 0）就是 0%。
                if (elapsed <= 0) m.gpu = 0;
                else m.gpu = (int) Math.max(0, Math.min(100,
                        Math.round(busy * 100.0 / elapsed)));
                return false;
            }
            case 'P': {
                // CPU 频率，节点是 kHz
                long khz = num(p[0], 0);
                m.cpuMhz = khz > 0 ? (int) Math.round(khz / 1000.0) : -1;
                return false;
            }
            case 'Q': {
                // GPU 频率，节点是 Hz
                long hz = num(p[0], 0);
                m.gpuMhz = hz > 0 ? (int) Math.round(hz / 1_000_000.0) : -1;
                return false;
            }
            case 'D': {
                // 电池温度，节点是 0.1℃。0 和明显越界的值都当成读不到
                long tenth = num(p[0], 0);
                m.battTempC = (tenth >= 50 && tenth <= 1000)
                        ? (int) Math.round(tenth / 10.0) : -1;
                return false;
            }
            case 'T': {
                // 四个候选里挑第一个说得通的：socd 可能是空节点（恒 0），
                // 留 5℃ 下限把 0 和没插值的哨兵值都滤掉。
                m.socC = -1;
                for (String s : p) {
                    long milli = num(s, 0);
                    if (milli >= 5000 && milli <= 150000) {
                        m.socC = (int) Math.round(milli / 1000.0);
                        break;
                    }
                }
                return false;
            }
            case 'J': {
                // CPU 结温，节点是毫摄氏度。取的是各核最高值，上不封顶到 105℃ ——
                // 这台机器的限频点是 105℃，结温贴着这个数往上冲正是要看见的东西。
                long milli = num(p[0], 0);
                m.tjC = (milli >= 5000 && milli <= 200000)
                        ? (int) Math.round(milli / 1000.0) : -1;
                return false;
            }
            case 'M': {
                if (p.length < 2) return false;
                long total = num(p[0], 0);
                long avail = num(p[1], 0);
                if (total > 0 && avail >= 0) {
                    m.memTotalKb = total;
                    m.memUsedKb = total - avail;
                }
                return false;
            }
            case 'B': {
                int level = (int) num(p[0], 0);
                m.batt = level <= 0 ? -1 : Math.min(100, level);
                return false;
            }
            case 'W': {
                // bv/bi/bp = 电池电压(µV)/电流(µA)/功率(µW)；uv/ui/uo = USB 输入侧；
                // bch = 电池是否正在充电（STATUS=Charging 折成的 0/1）
                if (p.length < 7) return false;
                long bv = num(p[0], 0);
                long bi = num(p[1], 0);
                long bp = num(p[2], 0);
                long uv = num(p[3], 0);
                long ui = num(p[4], 0);
                long uo = num(p[5], 0);
                boolean charging = num(p[6], 0) == 1;
                m.pwrRaw = "batt " + bv + "uV/" + bi + "uA/" + bp + "uW, usb "
                        + uv + "uV/" + ui + "uA/" + uo + (charging ? ", charging" : "");

                // µV × µA / 1e9 = mW
                long inMw = (uo > 0 && uv > 0 && ui > 0) ? uv * ui / 1_000_000_000L : 0;
                long batMw = bp != 0 ? Math.abs(bp) / 1000
                        : (bv > 0 && bi != 0 ? Math.abs(bv * bi) / 1_000_000_000L : 0);

                // 整机功率 = 充电器给的 + 电池给的（带符号）。
                // 电池在充电时它是「存的」不是「耗的」，要从整机里扣掉；其余情况都是电池在供电，加上。
                // 方向不看电流的正负号 —— 这台机器的驱动在放电时也报正值，
                // 只看 STATUS 才不会踩到符号约定的坑。三个场景就一个式子：
                //   拔电       inMw=0            → 只剩电池项
                //   旁路/满电  batMw=0           → 只剩输入项
                //   边充边用   inMw − batMw      → 扣掉存进电池的那部分
                long mw = charging ? Math.max(0, inMw - batMw) : inMw + batMw;
                m.pwrMw = (int) Math.min(999_999, mw);
                return false;
            }
            case 'F': {
                // 真实格式（每台 crtc 一组）：fps: 59.2 duration:1000000 frame_count:60
                // 八个 crtc 里只有正在出图的那个有非零值，取最大。
                // "F none" = 一个都读不到（不是 0，是根本没有可读文件）。
                m.fps = -1;
                boolean sawZero = false;
                boolean parsed = false;
                double best = -1;

                for (int i = 0; i + 1 < p.length; i++) {
                    if (!p[i].startsWith("fps")) continue;
                    double v;
                    try {
                        v = Double.parseDouble(p[i + 1]);
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    parsed = true;
                    if (v <= 0.5) {
                        sawZero = true;
                    } else if (v <= 300 && v > best) {
                        best = v;
                    }
                }

                // 兼容纯数字格式（万一哪天驱动改成只吐一个数）
                if (!parsed) {
                    for (String s : p) {
                        if ("none".equals(s)) continue;
                        double v;
                        try {
                            v = Double.parseDouble(s);
                        } catch (NumberFormatException e) {
                            continue;
                        }
                        parsed = true;
                        if (v <= 0.5) sawZero = true;
                        else if (v <= 300 && v > best) best = v;
                    }
                }

                if (best > 0) m.fps = (int) Math.round(best);
                else if (parsed && sawZero) m.fps = 0;
                return true;
            }
            default:
                return false;
        }
    }

    private static long num(String s, long def) {
        try {
            return Long.parseLong(s);
        } catch (Exception e) {
            return def;
        }
    }
}
