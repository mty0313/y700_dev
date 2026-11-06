#!/bin/zsh
# ============================================================================
# 构建「状态栏电池放大」RRO（KSU 预装模块）
#
# 用法:
#   ./make_scale_module.sh <字号dp> <矢量宽dp> <矢量高dp> <版本> <versionCode> [crop]
#   ./make_scale_module.sh 15 35.5 21.5 v2.3 13 "0,14,66,40"      # 放大原厂矢量
#   SRC_VECTORS=/tmp/shell_src ./make_scale_module.sh 15 34.2 18.8 v3.3 19   # 自定义重画
#
# 两种矢量来源:
#   默认        → gen_scaled_vectors.py：保留原厂 pathData，只改容器（等比放大）
#   SRC_VECTORS → 直接拷贝该目录的 XML（gen_shell_vectors.py 的重画模板）
#
# 前置: zui_systemui.apk 已 pull，orig_drawable/ 已解出电池矢量（两处都要用）。
# ============================================================================
set -euo pipefail
setopt null_glob

cd "$(dirname "$0")"

die() { print -u2 "错误: $*"; exit 1 }

TEXT_DP=${1:-13}
VEC_W=${2:-35}
VEC_H=${3:-21.7}
VERSION=${4:-v2.1}
VCODE=${5:-11}
CROP=${6:-0,-14,66,40}

BT=./build-tools
FW=./framework-res.apk
SRC=./scale_src
OUT=./scale_out
PKG=com.y700.batttext
MODULE_ID=battscale
if [[ -n "${SRC_VECTORS:-}" ]]; then
  MODULE_DESC="重画电池壳（2.5px 等宽细描边、大圆角，外沿约 72.5x40px）+ "
else
  MODULE_DESC="电池矢量等比放大（保留原厂外观）+ "
fi
ZIP=./batttext-${VERSION}.zip

[[ "$VCODE" == <-> ]] || die "versionCode 必须是整数"
# 实测盒子（ImageView 宽 wrap_content ≈ 83px 封顶、高 ≈ 45–60px）只对"等比放大"模式有意义，
# 自定义模板自己定尺寸，不再套这两个上限。
if [[ -z "${SRC_VECTORS:-}" ]]; then
  awk -v w="$VEC_W" 'BEGIN { exit (w <= 35.5) ? 0 : 1 }' \
    || die "矢量宽 ${VEC_W}dp 超过实测封顶（35.5dp ≈ 83px）"
  awk -v h="$VEC_H" 'BEGIN { exit (h <= 26.0) ? 0 : 1 }' \
    || die "矢量高 ${VEC_H}dp 超过实测封顶（26dp ≈ 61px）"
fi

[[ -x "$BT/aapt2" ]] || die "找不到 $BT/aapt2"
[[ -f "$FW" ]] || die "找不到 $FW"
[[ -d ./orig_drawable/res/drawable ]] || die "找不到 orig_drawable/，先解出电池矢量"

# ---------------------------------------------------------------- 1) 矢量
for d in "$SRC" "$OUT"; do
  [[ -n "$d" && "$d" == ./* ]] || die "拒绝清理可疑路径: '$d'"
  [[ -e "$d" ]] && rm -rf "$d"
done
mkdir -p "$SRC/res/values" "$SRC/res/drawable" "$OUT"
if [[ -n "${SRC_VECTORS:-}" ]]; then
  # 自定义模板（gen_shell_vectors.py 产出），已自带 width/height/viewport，不需要再缩放
  cp "$SRC_VECTORS"/*.xml "$SRC/res/drawable/" || die "复制自定义矢量失败"
  # 名字集合必须覆盖原厂全部变体：缺一个不会报错，只会让系统静默回落原厂图标
  STOCK=$(ls ./orig_drawable/res/drawable | sed 's/^stat_sys_battery_//;s/\.xml$//' \
          | grep -E '^(inner_|inner_health_|power_save_)' | sort)
  MADE=$(ls "$SRC/res/drawable" | sed 's/^stat_sys_battery_//;s/\.xml$//' | sort)
  MISSING=$(comm -23 <(print -r -- "$STOCK") <(print -r -- "$MADE"))
  [[ -z "$MISSING" ]] || die "缺少变体（会静默回落原厂）：$(print -r -- "$MISSING" | tr '\n' ' ')"
else
  python3 ./gen_scaled_vectors.py "$SRC/res/drawable" --size "${VEC_W},${VEC_H}" --crop "$CROP" \
    || die "矢量生成失败"
fi

# 2) 数值资源（字号按同一比例走，否则字与壳会脱节）
#    只覆盖 dimen，不碰 style/TextAppearanceBattery：
#    目标包的 style 里 textSize 就是 @dimen/status_bar_battery_text_size 引用，
#    改 dimen 会自动带过去；而一旦覆盖 style 就得把 textColor 写死，
#    浅色壁纸下会把数字变成白字（代码虽然会 setTextColor 覆盖，但没必要留这个坑）。
cat > "$SRC/res/values/batttext.xml" <<EOF
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <!-- 目标包原值 10dp；这里按缩放倍数同比放大 -->
    <dimen name="status_bar_battery_text_size">${TEXT_DP}dp</dimen>
</resources>
EOF

# ---------------------------------------------------------------- 3) 清单
cat > "$SRC/AndroidManifest.xml" <<EOF
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="${PKG}">
    <overlay
        android:targetPackage="com.android.systemui"
        android:priority="999"
        android:isStatic="true" />
    <application android:hasCode="false" android:label="电池放大" />
</manifest>
EOF

# ---------------------------------------------------------------- 4) 编译链接
"$BT/aapt2" compile --dir "$SRC/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" \
  -I "$FW" --manifest "$SRC/AndroidManifest.xml" \
  --min-sdk-version 31 --target-sdk-version 36 "$OUT/res.zip"
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks ./overlay.keystore --ks-pass pass:android --key-pass pass:android \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out "$OUT/batttext.apk" "$OUT/aligned.apk"

# ---------------------------------------------------------------- 5) 自检
echo "--- 自检 ---"
"$BT/apksigner" verify "$OUT/batttext.apk" >/dev/null 2>&1 || die "签名校验失败"

DUMP=$("$BT/aapt2" dump resources "$OUT/batttext.apk")
GOT=$(print -r -- "$DUMP" | grep -cE '^[[:space:]]+resource 0x[0-9a-f]+ drawable/stat_sys_battery_' || true)
WANT=$(ls "$SRC/res/drawable" | wc -l | tr -d ' ')
(( GOT == WANT )) || die "矢量数量不符：期望 $WANT，实际 $GOT"

print -r -- "$DUMP" | grep -qE 'dimen/status_bar_battery_text_size' || die "字号 dimen 没进包"
if print -r -- "$DUMP" | grep -qE 'style/TextAppearanceBattery'; then
  die "不该覆盖 TextAppearanceBattery（会把 textColor 写死成白色）"
fi

# 保留组不该出现（百分比关时仍走系统原图，不能被我们顶掉）
if print -r -- "$DUMP" | grep -qE 'drawable/(stat_sys_battery_pure_|stat_sys_battery_virtual_)'; then
  die "保留组被误编进包"
fi

# 抽查一个矢量的实际尺寸与视口，确认改写真的生效
SIZE=$(./build-tools/aapt2 dump xmltree --file res/drawable/stat_sys_battery_inner_100.xml "$OUT/batttext.apk" \
  | sed -nE 's/.*android:width\(0x[0-9a-f]+\)=([0-9.]+)dp.*/\1/p')
if [[ -n "${SRC_VECTORS:-}" ]]; then
  WANT_W=$(grep -m1 -oE 'android:width="[0-9.]+dp"' "$SRC/res/drawable/stat_sys_battery_inner_100.xml" | grep -oE '[0-9.]+')
else
  WANT_W=$VEC_W
fi
awk -v w="$SIZE" -v t="$WANT_W" 'BEGIN { exit (w > t - 0.01 && w < t + 0.01) ? 0 : 1 }' \
  || die "尺寸没写进去：宽度 $SIZE dp，期望 $WANT_W dp"
if [[ -z "${SRC_VECTORS:-}" ]]; then
  GREP_GROUP=$(./build-tools/aapt2 dump xmltree --file res/drawable/stat_sys_battery_inner_100.xml "$OUT/batttext.apk" \
    | grep -c "translateY")
  (( GREP_GROUP >= 1 )) || die "裁留白的 group 没进包"
fi
print "    抽查 inner_100 宽度 = ${SIZE}dp"

# ---------------------------------------------------------------- 6) KSU 模块
STAGE=./scale_staging
[[ -n "$STAGE" && "$STAGE" == ./* ]] || die "拒绝清理可疑路径: '$STAGE'"
if [[ -e "$STAGE" ]]; then rm -rf "$STAGE"; fi
mkdir -p "$STAGE/system/app/BattText"
cp "$OUT/batttext.apk" "$STAGE/system/app/BattText/BattText.apk"
cat > "$STAGE/module.prop" <<EOF
id=${MODULE_ID}
name=状态栏电池放大
version=${VERSION} (${TEXT_DP}dp / ${VEC_W}x${VEC_H}dp)
versionCode=${VCODE}
author=buddy
description=RRO 覆盖 com.android.systemui：${MODULE_DESC}百分比数字 10dp→${TEXT_DP}dp。isStatic=true，刷入重启一次生效；禁用或删除模块并重启即完全恢复。
EOF

if [[ -e "$ZIP" ]]; then rm -f "$ZIP"; fi
(cd "$STAGE" && zip -qr "$OLDPWD/$ZIP" . -x '.DS_Store')

LIST=$(unzip -Z1 "$ZIP")
for want in module.prop system/app/BattText/BattText.apk; do
  [[ "$LIST" == *"$want"* ]] || die "包里缺少 $want"
done
unzip -p "$ZIP" module.prop | grep -qx "id=${MODULE_ID}"      || die "module.prop id 不对"
unzip -p "$ZIP" module.prop | grep -qx "versionCode=${VCODE}" || die "module.prop versionCode 不对"

print ""
print "OK  $ZIP  ($(du -h "$ZIP" | awk '{print $1}'))"
print "    矢量       ${VEC_W} × ${VEC_H} dp${SRC_VECTORS:+（自定义模板 ${SRC_VECTORS}）}"
print "    字号       10dp -> ${TEXT_DP}dp"
print "    矢量       ${WANT} 个"
print "    sha256     $(shasum -a 256 "$ZIP" | awk '{print $1}')"
