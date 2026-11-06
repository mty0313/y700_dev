# 游戏助手「回桌面」按钮（Y700 / ZuiGameHelper）

在联想游戏助手侧边面板的**第 0 位（左上第一格）**插一个「回桌面」按钮，点一下 = 按 Home 回桌面。

- 不动系统文件、不改宿主 APK（priv-app + 平台签名，重签即失身份），只在 `com.zui.game.service` 进程内 hook
- 关闭开关或取消作用域 → 面板立刻恢复原样
- 当前版本 **0.3**，已在 TB323FU（ZUXOS 2.0.12.088 / Android 16）横屏实测通过（2026-11-06 17:45，见文末「已验证」）；
  竖屏与 pad 布局尚未验证

![结果](docs/结果-回桌面按钮.png)

> 横屏游戏内实拍（Tomb Raider 标题页，3040×1904 原图缩到 900px）。首格房子图标即「回桌面」，
> 下一位是原来的「智能旁路充电」，整体后移一格。

## 安装 / 启用

```bash
adb install -r module/build/y700-ghhome-0.3.apk
```

然后在**平板上手动**做两步（`adb shell` 没有 su，这是这台机器的老规矩）：

1. Vector（或 KSU 管理器 → 模块页里 Vector 那一行的「执行」）里**启用** `Y700 回桌面`
2. 勾作用域 `com.zui.game.service`

最后让进程重新加载：

```bash
adb shell am force-stop com.zui.game.service
# 重新进游戏，滑出侧边面板即可看到
```

## 验证

```bash
adb logcat -c && adb logcat -s Y700HOME
```

正常应依次看到：

```
loaded com.zui.game.service
已 hook FeatureListAdapter.submit
已 hook ContextCompat.getDrawable
开关 y700_gh_home = 1
已 hook ItemScreenShot.name / iconFgResId / onClick
已 hook ItemAbstract.iconFg / iconBg / status
条目已创建：com.zui.game.service.sys.item.ItemScreenShot
已插入第 0 位，列表 19 -> 20
hook 命中 name / iconFg / iconBg / iconFgResId / status
```

点一下按钮：

```
injectInputEvent HOME -> true / true
点击「回桌面」-> 已注入 HOME
```

`dumpsys activity activities | grep topResumedActivity` 应变成 `com.zui.launcher`。

## 开关

`Settings.System.y700_gh_home`（1 开 / 0 关，默认 1）：

```bash
adb shell settings put system y700_gh_home 0   # 关掉，条目消失
adb shell settings put system y700_gh_home 1   # 打开
```

## 回退

取消 Vector 里 `com.zui.game.service` 的作用域，或直接卸载 APK。模块只在进程内生效，脚本不写任何系统路径。

## 构建

```bash
cd module && ./build.sh        # 版本号在 build.sh 顶部（VERSION_CODE / VERSION_NAME），约 3~4 秒
```

输出 `module/build/y700-ghhome-<版本>.apk`，脚本末尾会让 `apksigner verify` 过一遍；中间件（classes / dex /
base.apk / aligned.apk）构完即删，`build/` 里只剩 APK。

工具链取工作区根的 `.build/`（`build-tools/` + `platform-36/android.jar`），JDK 必须是真 JDK ——
`build.sh` 会显式找 `~/Library/Java/JavaVirtualMachines/*`，**不会**退回 `command -v javac`
（本机那是 macOS 的系统桩，执行它会自己 exec 自己、永久卡住，见 `AGENTS.md` §8.1）。
签名用 `module/ghhome.jks`（口令 `ghhome`），跟 APK 一起入库，换签名会让 `adb install -r` 报签名冲突。

## 目录

```
module/src/com/y700/ghhome/
  MainHook.java      入口，只对 com.zui.game.service 初始化
  Hooks.java         列表注入点 + 图标落笔点；两处都成功才让条目生效（全有或全无）
  HomeItem.java      反射 new 宿主 ItemScreenShot 真实实例，插第 0 位；改文案/图标/状态/点击
  HomeKey.java       InputManager.injectInputEvent(KEYCODE_HOME)，失败降级 startActivity(HOME)
  HouseDrawable.java 自绘白色线条房子
  CircleDrawable.java 自绘 46dp 圆底（#596DFF，和邻居同色）
  Bridge.java        反射 / 日志工具（全部吞异常）
docs/                标注截图（进仓库）；调试截图放 .shots/，那个目录在 .gitignore 里
PLAN.md              探索结论、方案对比、干净度评估、踩坑记录（§10）、0.3 修订（§11）
REVIEW.md            代码审查：问题分级、修了什么、还剩什么
```

**为什么图标要 hook 三个地方**（`iconFgResId` / `iconFg` / `iconBg`）见 `PLAN.md` §3.4 与 §10 的踩坑记录：
`FeatureItemHolder` 会用 `ContextCompat.getDrawable(ctx, item.iconFgResId())` 把 databinding 画好的图标再覆盖一次。

## 已验证 / 未验证

`0.2` 已验证：横屏面板首格显示、图标与邻居一致、点击回桌面、面板重开图标不丢、
`y700_gh_home=0` 后条目消失且第 0 位回到「智能旁路充电」、再置 1 恢复。

`0.3` 变更（只加固，表现与 0.2 一致）：
1. `HomeKey` 现在校验 `injectInputEvent` 的返回值，真失败才降级 `startActivity(HOME)`；旧版无论成败都报「已注入」。
2. `create()` 失败时清空实例，不再留下「没被改写过的截屏格子」；连点 400ms 内合并成一次。
3. 两处 hook 改成「全有或全无」，`Bridge` 只对目标包初始化，`Application` 缓存，去掉几个死字段；图标 hook 加了兜底，异常不再往宿主抛。

`0.3` 已上机（2026-11-06 17:45，横屏游戏内）：
首格显示 / 图标与邻居一致；点击 → `injectInputEvent HOME -> true / true` → `com.zui.launcher` 到前台；
面板连续重开 4 次图标不丢、无 `ClassCastException`；`y700_gh_home=0` → 条目消失、第 0 位回到「智能旁路充电」，置 1 → 恢复。

> `status()` 仍然是宿主的（沿用 `ItemScreenShot` 构造里读到的 `key_screen_shot` 常量）。
> 0.3 一度改成自持，评估后回退：那个值是 ROM 特性表里的常量，用户改不了，也没有任何调用点会把它变成
> `DISABLE(2)`，属于「耦合」而不是「缺陷」，不值得多 hook 一层、多一个未经上机验证的行为差异。

未验证：竖屏与平板布局（`sub_panel_page_item_land` / `_for_pad` 走别的 binding 变体）。
