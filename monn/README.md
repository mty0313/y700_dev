# 监控条接管（Y700 / ZuiGameHelper）

接管游戏里那条悬浮监控条 `FloatingHwInfoView`：宿主只有 6 项、电量还受系统开关约束，
本模块把它们换成**单行、9 项数据、6 枚图标**的自有布局，数据能拿到的直接读宿主算好的
`TextView`，宿主没有的自己采。

- 不动系统文件、不改宿主 APK，只在 `com.zui.game.service` 进程内 hook
- 取消作用域 → 监控条立刻恢复官方样式
- 当前版本 **0.5.4**，已在 TB323FU（ZUXOS 2.0.12.088 / Android 16）横屏游戏内实测

## 有哪些项

| id | 含义 | 来源 |
|---|---|---|
| `fps` | 帧率 | 宿主 |
| `cpu` | CPU 频率 | 宿主 |
| `ctemp` | CPU 结温 | 自采（sysfs） |
| `gpu` | GPU 频率 | 宿主 |
| `gtemp` | GPU 结温 | 自采（sysfs） |
| `gpupct` | GPU 占用 | 自采（sysfs；RE7 冷启动会通过 KGSL ioctl 关掉 pwrscale，模块会自动调同一 ioctl 恢复） |
| `temp` | 机身温度 | 宿主 |
| `pwr` | 离电功耗 | 自采（`BatteryManager`） |
| `batt` | 电量 | 宿主 |
| `time` | 时间 | 宿主（不带图标） |

默认顺序按图标分组排（同图标的项挨在一起，避免出现「芯片…显卡…芯片…显卡」的跳变）：

```
fps,cpu,ctemp,gpu,gtemp,gpupct,temp,pwr,batt,time
```

条子高度 36dp（宿主原生 56dp）、组间距 12dp；项不变时宽度不抖（每个读数按最宽可能值预留槽位），
增减项时整条跟着变。

## 配置

`Settings.System.y700_mon_items`（CSV），**5 秒内热生效**，不用重启进程：

```bash
ADB="adb shell"
$ADB "settings put system y700_mon_items 'fps,cpu,ctemp,gpu,gtemp,gpupct,temp,pwr,batt,time'"
$ADB "settings put system y700_mon_items 'fps,gpu,gtemp,pwr,batt'"    # 精简
$ADB "settings delete system y700_mon_items"                          # 回默认
```

未知 id 会被忽略；全部非法时回落到默认值。

状态键（排查时 `settings get` 就能看，不用 root 翻 `/data/data`）：

| 键 | 含义 |
|---|---|
| `y700_mon_pin` | `1`/`0`，是否吸附在屏幕顶端 |
| `y700_mon_only` | 悬浮态下只显示哪一项（空 = 全部） |
| `y700_mon_pos` | `x,y`，上次的窗口内缩量 |
| `y700_mon_probe` | `1` 打开布局诊断（连续打印几次读数坐标） |

## 安装 / 启用

```bash
adb install -r module/build/y700-mon-0.5.3.apk
```

然后在**平板上手动**启用并勾作用域 `com.zui.game.service`（Vector 或 KSU 管理器里的 Vector 页），
再让宿主重新加载：

```bash
adb shell am force-stop com.zui.game.service
```

## 验证

```bash
adb logcat -s Y700MON
```

进游戏后应看到接管成功的日志，并且监控条变成单行、带自采项（功耗 / GPU 占用 / 结温）。

## 已知限制

- **拿不到 CPU 占用率**：`/proc/stat` 对 `platform_app` 域是 EACCES，只能用频率当负载代理。
- `pwr` 只做**电池侧离电功耗**；插电时显示 `0.0W` 含义是「电池没出力」，不是整机不耗电。
  已定案不给游戏助手加 root 去读充电器输入侧。
- 短按「只显示某一项」在宿主当前版本下已失效（实测 `onlyShowType` 不翻转），**拖动仍然有效**；
  要恢复得 hook `onTouchEvent` 并接管事件。
- **没有设置 UI**：目前只能 `settings put`。
- 灵动岛（游戏助手「游戏视野」里的 `IslandWindow`）**默认不接管**，保持官方样式——
  该形态下读数假设不成立（一排 `--`），接管只会更糟。

## 构建

构建会用系统 clang 交叉编译 `jni/kgslfix.c`（arm64 Android，纯 syscall）并用 build-tools 的 lld 链接；需要 Xcode Command Line Tools 的 `/Library/Developer/CommandLineTools/usr/bin/clang`（或 `CLANG=...` 覆盖）。

```bash
cd module && ./build.sh       # 版本号在 build.sh 顶部，约 3~4 秒
```

输出 `module/build/y700-mon-<版本>.apk`。工具链取工作区根的 `.build/`；`build.sh` 显式解析
真实 JDK，**不会**退回 `command -v javac`（本机那是会卡死的系统桩，见根目录 `AGENTS.md` §8.1）。

## 目录

```
module/src/com/y700/mon/
  MainHook.java   入口，只对 com.zui.game.service 初始化
  MonHooks.java   hook FloatingHwInfoView.onAttachedToWindow，换掉原生内容
  Bar.java        自有单行布局：图标分组、槽位预留、5s 配置热重载
  Items.java      监控项定义与 CSV 解析
  Icons.java      6 枚矢量图标
  Metrics.java    宿主 TextView 读取 + 自采项聚合
  Power.java      离电功耗（BatteryManager）
  Sampler.java    后台采样线程（频率 / 温度 / GPU 占用）
  State.java      吸附、单项、位置、诊断开关（Settings.System）
  Refl.java       反射 / 日志工具（全部吞异常）
```

过程记录（反编译结论、布局调参、触摸行为实测、灵动岛定论）不在本仓库，
留在本机 `local_analysis/monn/`。
