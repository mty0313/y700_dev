# 逐游戏刷新率锁定（Y700 / ZuiGameHelper）

在联想游戏助手的设置页里加一页「锁定刷新率」：**每个游戏单独设一个面板刷新率**，
进游戏时钉住，退出恢复。

- 不动系统文件、不改宿主 APK（priv-app + 平台签名，重签即失身份），只在 `com.zui.game.service` 进程内 hook
- 取消作用域 → 宿主立即恢复原样；`ext_force_refresh_rate_list` 里的条目可随时清掉
- 当前版本 **0.1**，作用于 TB323FU（ZUXOS 2.0.12.088 / Android 16）。
  三角洲、古墓丽影锁 60Hz 已实测（含重启后保留、退出恢复 120）；120/144/165 档没有逐档验证

## 入口

**系统设置 → 游戏助手 → 硬件特色 → 锁定刷新率**（右侧面板）。

打开后是整页列表：`当前 · <游戏名>` 排第一个，其余按名称排序。
点某一行弹档位单选：**跟随系统 / 60 / 90 / 120 / 144 / 165**。
列表最下面一行「添加游戏」，可以从全部已装应用里挑（含没有桌面图标的插件 / 运行库，
比如 JoiPlay 的 Ren'Py 插件——游戏跑在插件包的进程里，锁宿主包名没有用）。

左上角 X 或系统返回手势回到上一级页面。

## 安装 / 启用

```bash
adb install -r module/build/y700-rrn-0.1.apk
```

然后在**平板上手动**做两步（`adb shell` 没有 su，这是这台机器的老规矩）：

1. Vector（或 KSU 管理器 → 模块页里 Vector 那一行的「执行」）里**启用** `Y700 刷新率锁定`
2. 勾作用域 `com.zui.game.service`

最后让进程重新加载：

```bash
adb shell am force-stop com.zui.game.service
```

> 重装模块（换签名、`uninstall` + `install`）后，Vector 里的启用状态与作用域会一起丢失，
> 表现是「模块像没装一样」，且 logcat 里没有任何报错。重装完记得回去重新 enable + 勾作用域。
>
> `com.zui.pp` 是**可选项**：勾上以后 3~6 秒的兜底投票会被当场改写，不用等第 7 秒的重钉。
> 不勾也能用。

## 配置落在哪

全部在 `Settings.System`，卸载模块不影响：

| 键 | 内容 |
|---|---|
| `y700_rrn_locks` | `包名=档位;包名=档位`，本模块的单一真相（`ZuiPP` 进程也读它） |
| `y700_rrn_manual` | `包名;包名`，手动添加进列表的包（不依赖游戏助手的游戏分类） |
| `ext_force_refresh_rate_list` | 系统窗口层的强制列表，本模块按游戏增删，**保留别的程序写的条目** |
| `peak_refresh_rate` | 运行时被钉住的值；退出游戏由宿主恢复 |

```bash
adb shell "settings get system y700_rrn_locks"
adb shell "settings get system ext_force_refresh_rate_list"
```

## 原理（三段）

1. **UI**：hook 宿主的设置页容器，插一个 `PreferenceWithArrowBugfix` 入口；
   点进去是同一个 Fragment 换 `PreferenceScreen`，不开新 Activity。
2. **记录**：hook `initGameHelper(String)` / `onGameAppStart` / `onGameAppExit` 拿到当前游戏包名，
   按 `y700_rrn_locks` 查档位。
3. **钉住**：两道保险。`setPeakFps` 的入参当场改写，同时进游戏后第 7 秒、12 秒直接写
   `Settings.System.peak_refresh_rate`——ZuiPP 的 GameExplore 在 3~6 秒会兜底投票成最高档，
   只拦参数压不住。

## 验证

```bash
adb logcat -s Y700RRN
```

正常只看得到启动与 re-pin 结果（诊断日志默认关闭，`MainHook.DEBUG = true` 重构建才放开）：

```
loaded com.zui.game.service
hooks installed
re-pin <包名> -> 60
```

进游戏后：

```bash
adb shell settings get system peak_refresh_rate      # 应等于锁定档位
adb shell dumpsys display | grep -i fps              # 实际帧率
```

## 已知限制

- **只对「游戏助手会回调 `initGameHelper`」的包生效。** 助手不收录、不启动的包，
  锁不会触发；这种情况下只剩 `ext_force_refresh_rate_list` 的窗口层路径在起作用，
  而它压不住不声明刷新率、完全靠 ZuiPP 兜底的游戏。
- `ext_force_refresh_rate_list` 只投到窗口层（`WindowState.mFrameRateVote` / `SurfaceControl`），
  不是 `DisplayModeDirector` 的票，别指望它替代 `peak_refresh_rate`。
- 模块的 classloader 看不到宿主的 `androidx.preference`，所有 UI 类都靠反射 + `Proxy`，
  宿主升级换类名就会静默失效（打开时 toast「无法打开锁定刷新率页面」）。
- 只在 TB323FU / ZUXOS 2.0.12.088 上验证。换固件后类名、资源 id、设置键都可能变。

## 构建

```bash
cd module && ./build.sh       # 版本号在 build.sh 顶部，约 3~4 秒
```

输出 `module/build/y700-rrn-<版本>.apk`，脚本末尾让 `apksigner verify` 过一遍。
工具链取工作区根的 `.build/`；`build.sh` 显式解析真实 JDK，**不会**退回 `command -v javac`
（本机那是会卡死的系统桩，见根目录 `AGENTS.md` §8.1）。

## 目录

```
module/src/com/y700/rrn/
  MainHook.java     入口 + 诊断日志总开关 DEBUG（默认 false）
  Hooks.java        四个宿主 hook + 《整页返回》的 back hook
  SettingsUi.java   设置页：整页列表、档位弹窗、手动添加 / 移除
  RateStore.java    配置层：Settings 读写、列表同步、档位常量
  Pinner.java       运行时钉 peak_refresh_rate（7s / 12s 两次）
  Ctx.java          当前游戏包名的进程内缓存
  ZuiPpHooks.java   可选：勾了 com.zui.pp 作用域时改写兜底投票
```

过程记录（调查结论、踩坑、装机日志）不在本仓库，留在本机 `local_analysis/RRN/`。
