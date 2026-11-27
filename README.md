# y700_dev — 拯救者 Y700 五代（TB323FU）改造集合

本仓库是联想拯救者 Y700 五代平板上的一套改造：5 个 Vector（libxposed）模块、
1 套状态栏电池 RRO 的生成脚本，以及不依赖 Gradle / Android Studio 的构建脚本。

仓库只放**成品**：源码、构建脚本、面向使用者的说明。调查过程、证据集、调试笔记留在本机
`local_analysis/`（已在 `.gitignore` 里，不参与版本管理）。

所有代码只针对 **TB323FU / ZUXOS 2.0.12.088 / Android 16（API 36）** 这一个固件，
行为与数值都以这台机器为准。

设备：TB323FU / 骁龙 8 Elite Gen5（SM8850P）/ 24GB+1TB / 3040×1904 165Hz / Android 16。
系统保持官方锁定：KSU-Next + SUSFS 只提供 root 授权，分区未改、系统 jar 未替换。

---

## 项目一览

| 目录 | 类型 | 作用 | 版本 |
|---|---|---|---|
| [`RRN/`](RRN/) | Vector 模块 `com.y700.rrn` | 在游戏助手设置页提供逐游戏开关，运行时按配置钉 `peak_refresh_rate` | 0.1 |
| [`monn/`](monn/) | Vector 模块 `com.y700.mon` | 接管游戏助手悬浮监控条 `FloatingHwInfoView` | 0.5.3 |
| [`gamehelperHomeButton/`](gamehelperHomeButton/) | Vector 模块 `com.y700.ghhome` | 面板第 0 位加「回桌面」，点击注入 `KEYCODE_HOME` | 0.3 |
| [`noaccountx/`](noaccountx/) | Vector 模块 `com.y700.noaccountx` | 隐藏设置左栏顶部「账号和云服务」卡片（hook `getAvailabilityStatus()` → 3） | 0.1 |
| [`noredot/`](noredot/) | Vector 模块 `com.y700.noredot` | 屏蔽「系统更新」小红点（把 secure 键 `lenovo_ota_new_version_found` 钳在 0） | 0.1 |
| `.build/` | 构建脚本 + RRO 源 | 状态栏电池数字 overlay 生成器（7 族 85 个变体）等 | v3.3 |

作用域：`RRN` / `monn` / `gamehelperHomeButton` 是 `com.zui.game.service`；`noaccountx` 是
`com.android.settings`；`noredot` 是 `com.lenovo.tbengine`。互不干扰，可单独装/卸。

> 曾有一个普通 App `com.y700.gamehz`（`RR/`，维护 `ext_force_refresh_rate_list` + 刷新率磁贴，
> v1.24）：逐游戏锁定功能已由 `RRN` 覆盖，项目归档，源码不再入库，留在本机 `local_analysis/RR/`。

## 各项目的作用

**刷新率。** 游戏助手把列表里的游戏按 165Hz 拉满，而 `ext_force_refresh_rate_list`
只投到窗口层、最终面板模式由 `ZuiPP` 的 GameExplore 兜底重写成最高档。
`RRN` 在助手进程内按游戏补钉 `peak_refresh_rate`，压住「窗口不声明刷新率」的游戏。

**监控条。** 宿主自带的悬浮条只有 6 项，电量读数还依赖系统设置里的开关。
`monn` 在宿主进程内接管这个 View：宿主已有的项直接读它算好的 `TextView`，
宿主没有的（功耗、GPU 占用、CPU/GPU 结温）自己采，再统一图标重排成一行。

**状态栏电池。** 用 7 族 85 个矢量变体重画整套壳体与数字，做成 RRO，
不改 APK、不改框架。

**账号卡片。** 设置左栏顶部那张「账号和云服务」卡片由
`TopLevelLenovoAccountPreferenceController` 渲染；`noaccountx` 把它的
`getAvailabilityStatus()` 直接返回 3（不可用），框架随之跳过该 controller。
前身是预装静态 RRO `noaccount`（KSU 模块）——它只在 KSU 把 overlay 挂进 Settings
的 mount namespace 时有效，而 Settings 是 uid 1000，这条路依赖开机赛跑、不可靠，
**已作废**，改用 Vector 注入（`noaccountx`）。

**更新红点。** 设置「系统更新」红点与桌面角标读 secure 键
`lenovo_ota_new_version_found`；`noredot` 在 `com.lenovo.tbengine` 进程里把对该键的写入
强制改成 0，并主动清一次现值，红点不再出现。只掐写方，不碰 settings / launcher。

## 构建

无 Gradle、无 Android Studio，四步脚本：`javac → d8 → aapt2 → apksigner`。
工具链放在工作区根的 `.build/`（**不入库**）：

```
.build/
├── build-tools/35.0.0/        aapt2 / d8 / apksigner / zipalign
├── platform-36/android.jar    SDK stub（编译够用）
└── overlay.keystore           自签密钥（首次构建自动生成）
```

JDK 17 用系统装的即可（macOS 上在 `~/Library/Java/JavaVirtualMachines/`），脚本自己解析路径。

```bash
cd monn/module && ./build.sh
cd RRN/module && ./build.sh
cd gamehelperHomeButton/module && ./build.sh
cd noaccountx/module && ./build.sh
cd noredot/module && ./build.sh
```

- 签名密钥（`*.jks` / `*.keystore`）不在仓库里，各 `build.sh` 在密钥缺失时用 `keytool` 生成一个自签调试密钥。
- macOS 上不要用 `/usr/bin/javac`：那是会反复 exec 自身的系统 shim，会卡死；脚本已强制解析真实 JDK 路径。
- 构建正常 3~4 秒；耗时异常时先 `pgrep -fl javac`，看到裸 `javac` 就是撞上了上面那个 shim。

## 目录结构

```
AGENTS.md                    工作区纪律（设备操作红线、构建约定）
TB323FU_Y700_GEN5_2026.md    设备事实：机型、刷新率机制、工具链、刷机红线
RRN/                         Vector 模块：逐游戏刷新率锁定
monn/                        Vector 模块：监控条接管
gamehelperHomeButton/        Vector 模块：回桌面按钮
noaccountx/                  Vector 模块：隐藏账号与云服务卡片
noredot/                     Vector 模块：屏蔽系统更新红点
.build/                      构建脚本（二进制与密钥被 gitignore）
local_analysis/              本地研究过程产物（被 gitignore，含归档的 RR/gamehz）
```

## 文档

- [`TB323FU_Y700_GEN5_2026.md`](TB323FU_Y700_GEN5_2026.md) — 设备事实、刷新率机制、
  工具链，以及会把机器变砖的操作清单。
- [`AGENTS.md`](AGENTS.md) — 操作纪律：只读诊断可直接做，改设备状态必须先说明并获同意。
  在这个仓库上跑 agent 时应先读它。
- 各项目自带 `README.md`，写清功能、安装、配置键、验证命令与已知限制。
- 调查过程、证据集、实现笔记（`NOTES.md` / `PLAN.md` / 探测脚本）不在仓库里，
  留在本机 `local_analysis/`。

## 风险与免责

- **只对 TB323FU / ZUXOS 2.0.12.088 / Android 16 有效。** 换固件后类名、设置键、资源 id
  都可能变，模块会静默失效或让游戏助手崩溃——作用域里只勾 `com.zui.game.service` 试。
- 需要 root（KSU-Next 或同等的 Zygisk + libxposed 环境）。
- 仓库不提供签名密钥：覆盖安装旧包会 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，
  需要先 `pm uninstall` 再装（`Settings.System` 里的配置不受影响）。
- 刷机、改分区、动 `init_boot` 等内容只是记录，按自己的判断执行。

## 隐私

仓库不含签名密钥、设备截图、家庭 Wi-Fi SSID、内网 IP、设备序列号与 MAC。
文档中的这类值统一用 `<home-ssid>` / `<device-ip>` / `<device-serial>` 等占位符表示。

## 许可证

尚未指定。默认保留所有权利；如需复用其中的代码或结论，请先开 issue。
