# 代码 Review — scene_control_center（com.y700.scc）

日期：2026-11-04 · 版本：4.1 (versionCode 32) · 范围：src/ 6 个 Java 文件、AndroidManifest.xml、build.sh

> **状态（2026-11-06 核查，`pm list packages`）**：设备上已无 `com.y700.scc`。顶部监控条现由 Vector 模块
> `monn`（`com.y700.mon` 0.4.8）接管宿主原生 `FloatingHwInfoView`，不再走独立 App 这条路。
> 本文是 4.1 那次审查的存档，留作源码与设计参考，不随 monn 的迭代更新。

## 总评

整体质量高。拉模式采样、`set()` 差分重绘、单 su 会话、后台线程优先级这些设计都是对的。
以下问题按「准确性 → 性能 → 干净度」排列，标注了严重程度和建议修法。

---

## 一、准确性问题（建议修）

### A1. `Shell.tryExec` 忽略退出码 → `addTileToPanel` 可能误报成功 ⚠️

`Shell.java`：

```java
p.waitFor();          // 返回值被丢弃
return sb.toString(); // stdout 有内容（哪怕为空串）就算成功
```

- stderr 走的是单独管道，没人读；
- `cmd statusbar add-tile` 失败时错误信息进 stderr、stdout 为空，
  `tryExec` 返回 `""`（非 null），`addTileToPanel` 判 `!= null` 就当成功；
- 用户看到「已添加」但磁贴根本没进面板。

**修法**：用 `ProcessBuilder.redirectErrorStream(true)` 合并 stderr（RootChannel 已经这么做了，Shell 没跟上），并把退出码带出来 —— `addTileToPanel` 要求 `exitValue() == 0` 才算成功。

附带的理论风险：stderr 管道（64KB）没人读，子进程 stderr 写满会阻塞，
而 Java 阻塞在 stdout 的 readLine 上 → 死锁。现有命令输出都小，暂无现症，合并 stderr 后一并消除。

### A2. `RootChannel` 脚本 `pick()` 里 `t` 不清零（潜伏 bug）

脚本（Java 字符串里的 sh）：

```sh
for z in /sys/class/thermal/thermal_zone*; do
  [ -r "$z/type" ] && read t < "$z/type"    # 读不了时 t 保留上一轮的值
  if [ "$t" = "$1" ]; then echo "$z/temp"; return; fi
done
```

某个 zone 的 type 读不了时，`t` 是上一个 zone 的旧值，可能误匹配、选错温度节点。
root 下实际都能读，所以是潜伏 bug 而非现症。

**修法**：循环开头补一句 `t=''`。

### A3. 首次启动路径可能在主线程 fork su ⚠️

链路：`FloatService.onCreate → channel.start() → Shell.suPath()`。

- `suPath()` 无缓存时要挨个试 5 个 su 候选，每个都 fork + waitFor；
- MainActivity 的 `refresh()` 确实在后台线程预探测，但 `onToggle()` 不等探测完成就能拉起服务
  —— 竞态窗口里探测会发生在**前台服务的主线程**；
- 若 su 挂起（KSU 弹授权框等用户点），就是 ANR。

**修法**（涉及启动时序，动之前需确认）：
`onToggle` 里 `rootOk == null` 时先拦一下；或把 `channel.start()` 挪到后台线程，成功后再 `schedulePull(0)`。

---

## 二、性能

### 做对了的（已逐一验证逻辑）

| 设计 | 位置 | 效果 |
|---|---|---|
| 拉模式采样（脚本阻塞在 `read`） | RootChannel SCRIPT | 不采时进程睡死，熄屏 0 唤醒 |
| `set()` 跳过未变化的 `setText` | FloatService | 温度/电量这类慢变项省掉大半 measure/layout/draw |
| 读线程 `THREAD_PRIORITY_BACKGROUND` | RootChannel.readLoop | 采样不跟前台抢 CPU |
| 单 su 会话，不是每秒 `su -c` | RootChannel 整体 | 授权会话只走一遍，开销不落在被观测对象上 |
| MemTotal / CPS 路径只在脚本启动时读一次 | SCRIPT 头部 | 每拍只读会变的节点 |
| `stop()` 先关 stdin 再 `destroyForcibly` | RootChannel.stop | sh 收到 EOF 自然退出，**不留孤儿进程** |

### 可改可不改（当前 1 秒 1 拍的量级下无感，改了不亏）

1. `parseLine` 每行 `split("\\s+")` 都重新编译正则（约 11 行/秒）→ 提成 `static Pattern SPLIT`。
2. `Metrics.pwrRaw` 每拍都拼字符串，实际只有 1/10 的样本会被打日志 → 把拼装挪进日志分支。

---

## 三、干净度

| 位置 | 问题 | 修法 |
|---|---|---|
| MainActivity L12 | `import android.os.Build` 未使用 | 删 |
| MonitorTile.openApp() | `Build.VERSION.SDK_INT >= 34` 恒为真（build.sh `--min-sdk-version 34`），else 分支死代码 | 整块删掉只留 PendingIntent 版本 |
| Shell.tryExec | 两个 catch 块可合并 | 可留（注释写明了用途），改 A1 时顺手合掉也行 |

---

## 四、复查过没问题的（免得再担心的清单）

- **Items 四数组对齐**：KEYS / LABELS / TITLES / DEFAULTS 均 11 项，下标一一对应。
- **CPU 差分**：idle + iowait 计入空闲、首拍返回 `—`（不显示假 0%）、`dTotal <= 0` 防护都在。
- **GPU 占用**：按「上次读取以来的窗口值」直接相除、不做差分 —— 与该机型 gpubusy 语义一致（有注释佐证）。
- **功率单位换算**：µV×µA/1e9 = mW、bp(µW)/1000 = mW，量纲正确；bv·bi ≈ 1e13 无 long 溢出；999_999 mW 封顶合理。
- **充电三场景功率式**：拔电 / 旁路 / 边充边用一个式子覆盖，方向只看 STATUS 不看电流符号 —— 与注释一致。
- **F 行解析**：`startsWith("fps")` 对 `fps: 59.2 duration:...` 带空格格式匹配正确，"none" 与纯数字回退路径都能走通。
- **边界过滤**：温度 5–150/200℃、电池温 5–100℃、fps 0.5–300 帧，能滤掉 0 和哨兵值；cpu-hw-trip（恒 105000）已排除。
- **watt() 排版**：5 字符超宽自动降位（%.2f → %.1f → %d），与 typical("9.99W") 的预留宽度配合，宽度只增不抖。
- **熄屏处理**：`schedulePull` 被 `screenOn` 拦住；在途样本无害（render 一次而已，下一拍不再排）。
- **stop 后的尾巴**：reader 里 `if (running)` 守住 onError 不误报；迟到的 onSample 只会 render 到已摘下的 View，无害。
- **onDestroy 清理**：receiver / channel / prefs listener / window view / foreground notification 全撤，且有防御性 try-catch。
- **build.sh**：javac 失败靠「class 产物存在性」兜底检查，grep 过滤警告不会吞掉真错误。

---

## 五、建议的行动顺序

1. 直接修：A1（退出码 + stderr 合并）、A2（`t=''`）、§三 的 import / 死代码 —— 纯本地改动，改完 `./build.sh` 验证编译即可。
2. 需确认再修：A3（主线程 fork su）—— 行为变化，涉及服务启动时序。
3. 顺手可做：§二 的两条小优化。
