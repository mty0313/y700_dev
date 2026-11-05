#!/bin/zsh
# ============================================================================
# 把 make_overlay.sh 产出的 RRO APK 打成一个可直接刷入的 KSU/Magisk 模块包
#
# 用法:
#   ./make_module.sh <版本号> <versionCode> [字号dp] [容器宽dp] [容器高dp] [字体族]
#   ./make_module.sh v1.7 8 18 34 28 sans-serif-medium
#
# 产物:
#   ./batttext-<版本号>.zip
#
# 为什么必须打在 system/app/ 而不是 system/overlay/:
#   目标包与模块签名不同，PMS 的 assertOverlayIsValid 会拒绝非预装 overlay；
#   走预装路径（SCAN_AS_SYSTEM）才会跳过整个签名校验。
#   而 /system/overlay 根本不在 PMS 的扫描表里，放进去等于没装（v1 就死在这里）。
# ============================================================================
set -euo pipefail

cd "$(dirname "$0")"

die() { print -u2 "错误: $*"; exit 1 }

VERSION=${1:-v1.7}
VCODE=${2:-8}
TEXT_SIZE=${3:-18}
BOX_W=${4:-34}
BOX_H=${5:-28}
FONT=${6:-sans-serif-medium}

[[ -n "$VERSION" ]] || die "缺少版本号"
[[ "$VCODE" == <-> ]] || die "versionCode 必须是整数，收到 '$VCODE'"

STAGE=./module_staging
APK=./out/batttext.apk
ZIP=./batttext-${VERSION}.zip
MODULE_ID=batttext

# ---------------------------------------------------------------- 构建 APK
./make_overlay.sh "$TEXT_SIZE" "$BOX_W" "$BOX_H" "$FONT"
[[ -f "$APK" ]] || die "构建没有产出 $APK"

# ---------------------------------------------------------------- 打包
[[ -n "$STAGE" && "$STAGE" == ./* ]] || die "拒绝清理可疑路径: '$STAGE'"
if [[ -e "$STAGE" ]]; then rm -rf "$STAGE"; fi
mkdir -p "$STAGE/system/app/BattText"
cp "$APK" "$STAGE/system/app/BattText/BattText.apk"

cat > "$STAGE/module.prop" <<EOF
id=${MODULE_ID}
name=状态栏纯数字电量
version=${VERSION} (static, ${TEXT_SIZE}dp)
versionCode=${VCODE}
author=buddy
description=RRO 覆盖 com.android.systemui：百分比开启时隐藏电池图标，只显示 ${TEXT_SIZE}dp 电量数字；关闭「在状态栏显示电量百分比」后恢复系统原样图标。isStatic=true，刷入重启一次即自动生效。禁用或删除本模块并重启即完全恢复。
EOF

if [[ -e "$ZIP" ]]; then rm -f "$ZIP"; fi
( cd "$STAGE" && zip -qr "$OLDPWD/$ZIP" . -x '.DS_Store' )

# ---------------------------------------------------------------- 自检
echo "--- 模块自检 ---"
LIST=$(unzip -Z1 "$ZIP")
for want in module.prop system/app/BattText/BattText.apk; do
  [[ "$LIST" == *"$want"* ]] || die "包里缺少 $want"
done
# module.prop 必须能被解析出 id / versionCode，否则管理器会拒装
unzip -p "$ZIP" module.prop | grep -qx "id=${MODULE_ID}"        || die "module.prop 的 id 不对"
unzip -p "$ZIP" module.prop | grep -qx "versionCode=${VCODE}"   || die "module.prop 的 versionCode 不对"
# 包里的 APK 必须和刚构建的那份逐字节一致
unzip -p "$ZIP" system/app/BattText/BattText.apk | shasum -a 256 | awk '{print $1}' > /tmp/_mzip.sha
shasum -a 256 "$APK" | awk '{print $1}' > /tmp/_mapk.sha
diff -q /tmp/_mzip.sha /tmp/_mapk.sha >/dev/null || die "包里的 APK 与刚构建的不一致"

SHASUM=$(shasum -a 256 "$ZIP" | awk '{print $1}')
SIZE=$(du -h "$ZIP" | awk '{print $1}')
print ""
print "OK  $ZIP  (${SIZE})"
print "    version      ${VERSION} / code ${VCODE}"
print "    字号         ${TEXT_SIZE}dp"
print "    sha256       ${SHASUM}"
print ""
print "刷入后重启一次即可生效；恢复请禁用或删除模块后重启。"
