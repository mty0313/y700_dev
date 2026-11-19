# y700_dev — 拯救者 Y700 五代（TB323FU）改造集合

本仓库是联想拯救者 Y700 五代平板上的一套改造：1 个普通 App、3 个 Vector（libxposed）模块、
1 套状态栏电池 RRO 的生成脚本、2 份调查报告，以及不依赖 Gradle / Android Studio 的构建脚本。

所有代码只针对 **TB323FU / ZUXOS 2.0.12.088 / Android 16（API 36）** 这一个固件，
行为与数值都以这台机器为准。

设备：TB323FU / 骁龙 8 Elite Gen5（SM8850P）/ 24GB+1TB / 3040×1904 165Hz / Android 16。
系统保持官方锁定：KSU-Next + SUSFS 只提供 root 授权，分区未改、系统 jar 未替换。

---

## 项目一览

| 目录 | 类型 | 作用 | 版本 |
|---|---|---|---|
| [`RR/`](RR/) | 普通 App `com.y700.gamehz` | 维护 `ext_force_refresh_rate_list` + 「显示刷新率」磁贴 | 1.24 |
| [`RRN/`](RRN/) | Vector 模块 `com.y700.rrn` | 在游戏助手设置页提供逐游戏开关，运行时按配置钉 `peak_refresh_rate` | 0.1 |
| [`monn/`](monn/) | Vector 模块 `com.y700.mon` | 接管游戏助手悬浮监控条 `FloatingHwInfoView` | 0.5.3 |
| [`gamehelperHomeButton/`](gamehelperHomeButton/) | Vector 模块 `com.y700.ghhome` | 面板第 0 位加「回桌面」，点击注入 `KEYCODE_HOME` | 0.3 |
| `.build/` | 构建脚本 + RRO 源 | 状态栏电池数字 overlay 生成器（7 族 85 个变体）等 | v3.3 |
| [`battAnalysis/`](battAnalysis/) | 调查 | 锁屏耗电的 batterystats 分析脚本与报告 | — |
| [`abnormalWindowAnalysis/`](abnormalWindowAnalysis/) | 调查 | 窗口状态异常（小窗残留 / `visible` 不收敛）导致 CPU 异常的报告与证据集 | — |
| [`rootProcedure/`](rootProcedure/) | 资料 | Root 实操、EFISP / QDL 工具、状态栏电池方案 | — |

三个 Vector 模块的作用域都只有 `com.zui.game.service`，互不干扰，可单独装/卸。

## 各项目的作用

**刷新率。** 游戏助手把列表里的游戏按 165Hz 拉满，但 `ext_force_refresh_rate_list`
只投到窗口层，最终面板模式由 `ZuiPP` 的 GameExplore 兜底重写成最高档。
因此分为两条路：普通 App 维护强制列表；需要压住「窗口不声明刷新率」的游戏时，
模块在助手进程内补钉 `peak_refresh_rate`。

**监控条。** 宿主自带的悬浮条只有 6 项，电量读数还依赖系统设置里的开关。
`monn` 在宿主进程内接管这个 View：宿主已有的项直接读它算好的 `TextView`，
宿主没有的（功耗、GPU 占用、CPU/GPU 结温）自己采，再统一图标重排成一行。

**状态栏电池。** 用 7 族 85 个矢量变体重画整套壳体与数字，做成 RRO，
不改 APK、不改框架。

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
`RR/build` 是指向 `../.build` 的软链。

```bash
cd RR/gamehz && ./build.sh 24 1.24      # 参数：versionCode versionName
cd monn/module && ./build.sh
cd RRN/module && ./build.sh
cd gamehelperHomeButton/module && ./build.sh
```

- 签名密钥（`*.jks` / `*.keystore`）不在仓库里，各 `build.sh` 在密钥缺失时用 `keytool` 生成一个自签调试密钥。
- macOS 上不要用 `/usr/bin/javac`：那是会反复 exec 自身的系统 shim，会卡死；脚本已强制解析真实 JDK 路径。
- 构建正常 3~4 秒；耗时异常时先 `pgrep -fl javac`，看到裸 `javac` 就是撞上了上面那个 shim。

## 目录结构

```
AGENTS.md                    工作区纪律（设备操作红线、构建约定）
TB323FU_Y700_GEN5_2026.md    设备事实：机型、刷新率机制、工具链、刷机红线
RR/                          gamehz（普通 App）
RRN/                         Vector 模块：逐游戏刷新率锁定
monn/                        Vector 模块：监控条接管
gamehelperHomeButton/        Vector 模块：回桌面按钮
battAnalysis/                耗电分析
rootProcedure/               root 实操与工具
.build/                      构建脚本（二进制与密钥被 gitignore）
```

## 文档

- [`TB323FU_Y700_GEN5_2026.md`](TB323FU_Y700_GEN5_2026.md) — 设备事实、刷新率机制、
  工具链，以及会把机器变砖的操作清单。
- [`AGENTS.md`](AGENTS.md) — 操作纪律：只读诊断可直接做，改设备状态必须先说明并获同意。
  在这个仓库上跑 agent 时应先读它。
- 各项目自带 `README.md` / `NOTES.md` / `ENV.md`，记录实现细节与已知问题。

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
