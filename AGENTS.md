# AGENTS.md — y700_dev 工作区总纲

工作区对应的实体是一台**在用主力平板**：联想拯救者 Y700 五代（TB323FU），
ZUXOS 2.0.12.088 / Android 16，已 root（KSU-Next + SUSFS）但**刻意保持官方锁定状态**，
属于脆弱平衡。因此：**在设备上留下任何痕迹的动作，默认禁止；不确认就不做。**

设备事实、工具链、刷新率机制、Vector 模块契约、刷机红线等通用内容见
`TB323FU_Y700_GEN5_2026.md`（本目录），本文件只保留操作纪律与项目索引。

---

## 1. 可以直接做：只读诊断

以下操作不改变设备状态，不需要事先请示：

- `adb shell` 下的 `dumpsys` / `getprop` / `settings get` / `settings list`
- `ls` / `cat` / `ps` / `find` / `df` / `head` / `grep`
- `logcat -d`（只 dump，不跟随）
- 本机（Mac）上读写文件、跑构建脚本、跑分析脚本

## 2. 必须先说明、并拿到明确同意

**任何会改变设备状态的操作，先讲清楚要做什么、为什么、怎么撤，等用户点头再执行。**

| 类别 | 例子 |
|---|---|
| 起后台/常驻进程 | `logcat -f`、`nohup`、`setsid`、任何 `&` 常驻脚本 |
| 往设备写文件 | `/sdcard`、`/data/local/tmp`、`/data/local/*`、`/data/adb` |
| 改系统设置 | `settings put`、`setprop`、`cmd overlay enable/disable` |
| 装/卸/冻/解冻应用 | `pm install`、`pm uninstall`、`pm disable` |
| 电源与显示动作 | `reboot`、`am force-stop`、`svc power`、`wm size/density` |
| 动分区或引导 | fastboot 刷写、EDL、KSU 模块装/卸、efisp / init_boot 相关 |
| 动 root 授权 | 尝试绕过 KSU 授权、改 su 相关配置 |

其中**最容易被顺手做掉、也最烦人的是"起个 logcat 抓日志"**——它会在设备上常驻、写盘、
干扰 suspend 行为，还会污染正在排查的故障现象。**这条必须先问。**

## 3. 布置之前先查有没有现成的

不要重复造轮子。设备上可能已经有等价机制在跑，先 `ps` 看一眼再决定。

已知的例子（2026-11-03 踩过）：

- ZUXOS 自带 3 个 `logcat` 在持久化落盘，写 `/data/local/newlog/{curlog,aplog}/logcats/`，
  其中一个还带 `-b kernel`，轮转容量远大于自己布的。→ 想抓日志先看这里，别自己起一个。
- 这些文件是 `system:system 0640`，adb shell 读不了，`cp`/`adb pull` 都不行，要 root。

## 4. 用完必须撤，并且给出验证

- 撤完要**实测确认**，不能口头说"撤了"：
  - 进程：`ps -A | grep <name>` 应为空
  - 文件：`ls -l <path>` 应报 No such file
- **不允许留过夜的后台进程或观察点。**
- 任务结束时主动汇报："我在设备上做了什么、撤了什么、还剩下什么"。

## 5. 汇报要求

每次碰过设备，回复里必须有一条明确的记账：

```
设备侧写操作：
  1. xxx —— 已撤 / 未撤（原因）
  2. ...
未做：settings put / 装包 / 动分区 / 动模块
```

不要用"已经清理干净了"这种结论代替清单。

## 6. 已有的历史遗留（不是 agent 造的，别乱删）

`/data/local/tmp` 下这些是用户 2026-11-02 自己活动留下的，**不要动**：

```
binder.so  scene-daemon  toolkit/  measure.sh  rate.sh  rate2.sh  input_devices
```

`/data/local/newlog` 下约 670MB 日志是系统自带，也不要动。

---

## 7. 工作区布局

| 目录 | 一句话 | 主文档 |
|---|---|---|
| `.build/` | 编译工具链（隐藏目录）：`build-tools/`（35.0.0）+ `platform-36/android.jar` + `overlay.keystore`；JDK 用系统 17 | `TB323FU_Y700_GEN5_2026.md` §4 |
| `RRN/` | Vector 模块：hook 游戏助手做逐游戏刷新率锁定 + 设置页列表（当前主力） | `RRN/README.md` |
| `monn/` | Vector 模块：接管游戏助手监控条 `FloatingHwInfoView`（设备上现役的监控条） | `monn/README.md` |
| `gamehelperHomeButton/` | Vector 模块：游戏助手面板第 0 位加「回桌面」按钮（hook `FeatureListAdapter.submit` + 注入 HOME） | `gamehelperHomeButton/README.md` |
| `noaccountx/` | Vector 模块：隐藏设置左栏顶部「账号和云服务」卡片（hook `TopLevelLenovoAccountPreferenceController.getAvailabilityStatus` → 3）。前身是 `.build/make_noaccount.sh` 打的静态 RRO，已证实对 uid 1000 不可靠（已作废） | `noaccountx/README.md` |
| `noredot/` | Vector 模块：屏蔽「系统更新」小红点（hook `com.lenovo.tbengine` 的 `SystemSettings.putSecureSetting`，把 `lenovo_ota_new_version_found` 钳在 0） | `noredot/README.md` |
| `local_analysis/` | 本地研究过程产物（调查报告、证据集、`NOTES.md` / `PLAN.md`、探测脚本、root 实操资料、**已归档的 `RR/`（gamehz App）**）。**在 `.gitignore` 里，不入库** | 各子目录自带文档 |

注：`local_analysis/rootProcedure/tools/qdl/` 是 vendored 的 QDL 仓库，其自带的 `AGENTS.md` 属于上游文件，
不适用本工作区纪律，保留原样。仓库只展示成品；过程产物一律放 `local_analysis/`，不做版本管理。

---

## 8. 构建（所有子项目统一，2026-11-05 定）

各子项目都是免 Gradle 的脚本构建（`javac → d8 → aapt2 → 打包 → apksigner`），
工具链统一取工作区根目录 `.build/`，**全程不联网**（不解析依赖、不连仓库，换镜像站没有意义）。
正常出包时间 **3~4 秒**；明显超过这个时间就是卡住了，不是"慢"。

### 8.1 JDK 必须显式定位，禁止 `command -v javac` 兜底

本机 PATH 上的 `javac` 是 `/usr/bin/javac` —— macOS 的系统桩（135 KB 的 Mach-O universal，
与 `/usr/bin/java` 共 inode）。**执行它会反复 exec 自身**：进程状态 `R`、单核 60~100% CPU、
RSS 只有 ~2MB、CPU time 无限增长、永不返回，脚本输出停在 `--- N/6 编译 Java ---` 之后。
真 JDK 在 `~/Library/Java/JavaVirtualMachines/ms-17.0.18/Contents/Home`。

别被 `time` 骗了：它只统计父 shell，子进程烧掉的 CPU 不计入，看上去像「0 秒、0% CPU」。
判定一律用 `pgrep -fl javac`：出现**裸 `javac`**（不是绝对路径）且 CPU 时间在涨，就是撞上了。

统一写法（`$BASE` = 该脚本里 `.build` 的相对路径，`$TOOL` 同理）：

```zsh
JAVAC=""
for j in "$BASE"/jdk-*/Contents/Home/bin/javac "$BASE"/jdk-*/bin/javac \
         "$HOME"/Library/Java/JavaVirtualMachines/*/Contents/Home/bin/javac \
         /Library/Java/JavaVirtualMachines/*/Contents/Home/bin/javac; do
  [[ -x "$j" ]] && JAVAC="$j" && break
done
[[ -n "$JAVAC" ]] || die "找不到真实 JDK 的 javac（不要用 /usr/bin/javac，本机它是会卡住的 shim）"
export JAVA_HOME=$(cd "$(dirname "$JAVAC")/.." && pwd)   # d8/apksigner 内部也调 java
export PATH="$JAVA_HOME/bin:$PATH"
```

配套两条：脚本里有 `jdk-*` 通配就必须 `setopt null_glob`（否则无匹配直接退出）；
调用 javac 一律用 `"$JAVAC"`，不要裸 `javac`。

已按此改并实测通过：`monn/module`、`RRN/module`、`gamehelperHomeButton/module`
（后者原先指向工作区外的 `../../y700gen5RR/build` 且保留 `command -v javac` 兜底，2026-11-06 一并改正；
`topMon` 也曾按此改过，该工程已于 2026-11-13 删除）。
`local_analysis/monn/module.bak-0.1`（v0.1 冻结快照）和 `local_analysis/rootProcedure/**`（历史资料）
保持原样，不作范例（两者都已移出仓库，不再参与构建）。

### 8.2 构建被中断后必须清孤儿 javac

卡住的 javac **不会**随父 shell 退出（会被 reparent 到 1），继续占满一个核，且不占内存，
Activity Monitor 里不显眼。构建中断 / 超时 / Ctrl-C 之后必须查一次：

```bash
pgrep -fl javac                                   # 裸 javac 就是漏网的
ps -o pid,ppid,stat,etime,time,rss,command -p <pid>
kill -9 <pid>
pgrep -fl javac                                   # 必须为空
```

已清理记录：2026-11-05 23:38 杀掉 3 个（81911 / 86902 / 92259，累计空转约 80 分钟 CPU），
之后系统无残留。
