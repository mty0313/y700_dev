# noredot — 屏蔽「系统更新」小红点

Vector 模块（libxposed API 102），作用域 `com.lenovo.tbengine`。

## 做什么

设置里的「系统更新」红点、以及桌面图标角标，都由 **secure 键
`lenovo_ota_new_version_found`** 驱动。经 2026-11-20 对设备
`/system/priv-app/UDSEngine/UDSEngine.apk` 的 dexdump 核对：

- 该键**唯一写方**是 `com.lenovo.tbengine`：
  `WorkFlowManager.updateOtaCurrentStat()` → `utils.SystemSettings.putSecureSetting(Context, "lenovo_ota_new_version_found", Integer)`；
  workflow==NEW_VERSION_FOUND 写 1，==INIT/REBOOT_INSTALL 写 0。
- 代码里那个「3 天不管就回收」（`OtaPolicy.isLastNewVersionFoundTimeOver()`，常量
  259,200,000ms）是**惰性分支而非定时器**；而且 `startDownload()` 会先把
  `mLastNewVersionFoundTime` 清 0，使该判据恒 false → 红点永远停在 1，不会自己掉。

本模块**只掐写方**（作用域仅 `com.lenovo.tbengine`，不碰 settings / launcher）：

1. hook `SystemSettings.putSecureSetting`：凡写 `lenovo_ota_new_version_found`，
   值一律改成 **0** → 从此写不回 1；
2. hook `OtaPolicyManager.getOtaPolicy(Context)`：首次拿到 Context（解锁即触发）时
   主动把该键清 0 → 装上后现存红点立刻消失，不必等下一次写事件。

## 构建

```bash
cd noredot/module && ./build.sh      # 约 4 秒
# 产物 build/y700-noredot-0.1.apk
```

工具链取工作区根 `.build/`（build-tools 35.0.0 + platform-36/android.jar）。
首次构建自动生成 `noredot.jks`（口令 `noredot`，已在 `.gitignore` 的 `*.jks` 里）。

## 安装 / 生效

```bash
adb install -r -g module/build/y700-noredot-0.1.apk
# Vector 管理器 → 模块 → 「屏蔽更新红点」→ 打开开关
#   → 勾选作用域「UDS real time engine (com.lenovo.tbengine)」→ 应用
am force-stop com.lenovo.tbengine      # 作用域「下次启动生效」，进程会自起
```

`staticScope=true`：作用域由模块 `scope.list` 固定，管理器里仍要手动勾一次。

验证：

```bash
adb shell settings get secure lenovo_ota_new_version_found   # 期望 0
adb shell 'logcat -d | grep Y700NOREDOT'                     # 期望见到 cleared ... -> 0
```

## 回滚

- 关掉模块开关 → `am force-stop com.lenovo.tbengine`；或
- `adb uninstall com.y700.noredot`

## 说明 / 风险

- 只改这一个 secure 键，不动 tbengine 进程存活、不动 `lenovo_ota_process` 等其它键，
  不碰 settings / launcher，不涉及 bootloop 风险（tbengine/ue.device 耦合那件事只是
  指「禁用/冻结 tbengine」，本模块不做）。
- OTA 本身仍是冻结状态（`com.lenovo.ota` disabled、`ota_disable_automatic_update=1`），
  本模块只是把「提醒」一起掐掉。
