# noaccountx — 隐藏设置左栏的「账号和云服务」卡片

Vector 模块（libxposed API 102），作用域 `com.android.settings`。

## 做什么

设置首页左栏最上面那张「账号和云服务 / 个人云 · 登录」卡片，是
`com.lenovo.settings.homepage.controller.TopLevelLenovoAccountPreferenceController`
渲染的。它的可见性由 `getAvailabilityStatus()` 决定（2026-11-20 从设备上的
`/system/priv-app/ZuiSettings/ZuiSettings.apk` 反编译核对）：

```smali
v2 = ZuiConfig.getBoolean(mContext, R.bool.zui_config_show_top_level_lenovo_account)
if (LenovoUtils.isRowVersion()) return 3
if (LenovoUtils.isCtaVersion())  return 3
return v2 ? 0 : 3
```

本模块把该方法整体替换成 `return 3`（CONDITIONALLY_UNAVAILABLE），框架随即跳过这个
controller，卡片不再出现。做法与 Row/CTA 版本走的分支完全一致，没有副作用。

## 为什么不用 RRO 了

原来的 `noaccount` 是 KSU 模块：把静态 RRO 预装到 `/system/app/NoAccount/`，覆盖
`bool/zui_config_show_top_level_lenovo_account=false`。它只在
**KSU 把模块挂载进 com.android.settings 的 mount namespace** 时才有效，而 Settings 是
uid 1000（system）：`ksud profile` 的 `umount_modules=false` 对 uid 1000 **不生效**，
这些进程只能继承 zygote 的命名空间 —— 能不能看见挂载取决于开机时 ksud 与 zygote 的先后。

2026-11-19 02:12 那次开机抢输了，模块从此静默失效（日志里
`statfs(/system/app/NoAccount/NoAccount.apk) failed: No such file or directory`），
且重启 Settings 也救不回来（同 uid 的 `com.android.keychain` 晚了 26 小时启动，照样看不见）。

详见 `TB323FU_Y700_GEN5_2026.md` §3.2 与 `.workbuddy/memory/2026-11-20.md`。
Vector 注入走 Zygisk，不依赖挂载，跨重启稳定。

## 构建

```bash
cd noaccountx/module && ./build.sh      # 约 4 秒
# 产物 build/y700-noaccountx-0.1.apk
```

工具链取工作区根 `.build/`（build-tools 35.0.0 + platform-36/android.jar），
首次构建自动生成 `noaccountx.jks`（口令 `noaccount`，已在 .gitignore 里）。

## 安装 / 生效

```bash
adb install -r -g module/build/y700-noaccountx-0.1.apk
# Vector 管理器 → 模块 → 隐藏账号卡片 → 打开开关 → 勾选「设置 (com.android.settings)」→ 应用
am force-stop com.android.settings     # 作用域「下次启动生效」
```

`META-INF/xposed/module.prop` 里 `staticScope=true`：作用域由模块的 `scope.list` 固定，
管理器里仍要手动勾一次（勾选框旁标注「由模块固定」）。

## 回滚

- 关掉模块开关 → `am force-stop com.android.settings`；或
- `adb uninstall com.y700.noaccountx`

## 设备侧记账（2026-11-20 首次上线）

- 安装 `com.y700.noaccountx`（uid 10299），Vector 里启用 + 勾 `com.android.settings`。
- 旧的 KSU 模块 `noaccount` 未动（仍在 `/data/adb/modules/noaccount`）。两者覆盖的是同一个
  bool，效果一致、不冲突；想清理可在 KSU 管理器里删掉它再重启。
