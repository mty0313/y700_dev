#!/bin/zsh
# ============================================================================
# 构建「状态栏纯数字电量」RRO 覆盖包 —— 只产出 APK，不打包模块
#
# 用法:
#   ./make_overlay.sh [字号dp] [容器宽dp] [容器高dp] [字体族]
#   ./make_overlay.sh 18 34 28 sans-serif-medium
#
# 环境变量:
#   STATIC=true|false   overlay 是否静态，默认 true
#                       true  → 预装即启用，刷入重启一次就生效（分发用）
#                       false → 预装后是禁用状态，需再 enable + 重启一次
#
# ---------------------------------------------------------------------------
# 覆盖范围（v1.6 起不再全量抹掉，务必先读）：
#
# SystemUI 的 BatteryMeterView 有 5 组电池图标，走哪一组由两个开关决定：
#   isShowPercent()  → 系统设置里的「在状态栏显示电量百分比」
#                      = Settings.System.status_bar_show_battery_percent
#   isPowerSave()    → 省电模式
#
#   百分比开 → INNER_BATTERY_ICON            stat_sys_battery_inner_*
#              HEALTH_BATTERY_ICON_PERCENTAGE stat_sys_battery_inner_health_*
#              POWER_SAVE_BATTERY_ICON        stat_sys_battery_power_save_*
#   百分比关 → PURE_BATTERY_ICON             stat_sys_battery_pure_*
#              HEALTH_BATTERY_ICON            stat_sys_battery_pure_health_*
#   旁路供电 → 无条件覆写                     stat_sys_battery_virtual_battery_*
#
# 所以：只有「百分比开」那三组该变透明（数字顶上去，视觉上就是纯数字）；
# 「百分比关」那两组必须原样保留，否则关掉开关后图标和数字同时消失，
# 右上角留下一个空洞 —— 这正是 v1.5 的问题。
# 虚拟电池那两张同理必须保留：该状态下 setPercentTextAtCurrentLevel() 会把
# 数字文本框设成 GONE，只靠图标显示，抹掉又是一片空白。
#
# 名单文件 inner_names.txt 是 SystemUI 里电池图标的**全量清单**（143 个，来自
# 资源表），本脚本按 KEEP_PREFIX 把它拆成「要覆盖的」和「不碰的」，并在下面
# 断言拆分结果，避免以后有人手改清单导致某些组被静默抹掉。
# ---------------------------------------------------------------------------
# 以下三条是实测结论，改参数之前先读，否则容易改出"看着改了其实没改"的假配置：
#
# 1) 容器高度不受本脚本控制。
#    目标代码里 BatteryMeterView 的容器高度取 @dimen/status_bar_icon_height，
#    本机 sw480dp 配置 = 48dp（112px），ImageView 的 LayoutParams 是 match_parent。
#    所以下面的 BOX_H 只影响矢量自身固有高度，对实际排版没有作用，保留仅为可读性。
#
# 2) 容器宽度 = 透明矢量的固有宽度（wrap_content），BOX_W 才是唯一真正有效的排版参数。
#    它决定数字文本框有多宽 → 进而挤动状态栏左侧的图标。给太窄会裁切数字。
#    实测（v1.6 真机截图，18dp / 密度 374、2.3375 px/dp）：
#      * 单个数字 advance ≈ 0.60em；18dp 字号 42.1px → 每位约 26px
#      * 两位数（如 "98"）墨迹 51px；三位数 "100" 整宽约 76px ≈ 32.4dp
#    所以 34dp 是三位数的实际安全下限（留 3.7px 余量），再窄 "100" 就会贴边。
#    视觉影响：容器右边缘被固定在充电闪电左侧，缩小 BOX_W 会让数字整体右移，
#    左右两边的空隙同时减少 Δ/2（Δ = 减少的 dp 数）。
#
# 3) 字重改不了。
#    目标代码 updateShowPercent() 里会 setTypeface(Typeface.defaultFromStyle(BOLD))，
#    style 里的 fontFamily 会被无条件覆盖。这里保留原厂值，只为不改变任何边缘路径。
#    想要更细只能调小字号。
# ============================================================================
set -euo pipefail

cd "$(dirname "$0")"

TEXT_SIZE=${1:-18}
BOX_W=${2:-34}
BOX_H=${3:-28}
FONT=${4:-sans-serif-medium}
STATIC=${STATIC:-true}

BT=./build-tools
FW=./framework-res.apk
NAMES_FILE=./inner_names.txt
SRC=./overlay_src
OUT=./out
PKG=com.y700.batttext

# ---------------------------------------------------------------- 参数校验
die() { print -u2 "错误: $*"; exit 1 }
warn() { print -u2 "警告: $*" }

[[ "$TEXT_SIZE" == <-> ]] || die "字号必须是整数，收到 '$TEXT_SIZE'"
[[ "$BOX_W"    == <-> ]] || die "容器宽必须是整数，收到 '$BOX_W'"
[[ "$BOX_H"    == <-> ]] || die "容器高必须是整数，收到 '$BOX_H'"
(( TEXT_SIZE >= 8  && TEXT_SIZE <= 32 )) || die "字号超出合理范围 8..32dp: $TEXT_SIZE"
(( BOX_W     >= 12 && BOX_W     <= 96 )) || die "容器宽超出合理范围 12..96dp: $BOX_W"

# 数字是居中的，宽度必须留出余量，否则三位的 100/888 会被裁掉。
# 实测单个数字 advance ≈ 0.60em，三位数 ≈ 1.85×字号；这里按 1.85× 作为下限。
MIN_W=$(( (TEXT_SIZE * 185 + 99) / 100 ))
(( BOX_W >= MIN_W )) || die "容器宽 ${BOX_W}dp 太窄，${TEXT_SIZE}dp 字号至少需要 ${MIN_W}dp，否则数字会被裁切"

[[ "$STATIC" == (true|false) ]] || die "STATIC 只能是 true 或 false，收到 '$STATIC'"
[[ -x "$BT/aapt2"     ]] || die "找不到 $BT/aapt2（build-tools）"
[[ -x "$BT/apksigner" ]] || die "找不到 $BT/apksigner"
[[ -x "$BT/zipalign"  ]] || die "找不到 $BT/zipalign"
[[ -f "$FW"           ]] || die "找不到 $FW（需从设备 pull 的 framework-res.apk）"
[[ -f "$NAMES_FILE"   ]] || die "找不到 $NAMES_FILE"

# ---------------------------------------------------------------- 名单校验
# 名单里出现目标包不存在的资源名不会报错，只会静默失效（真正的坑），
# 所以这里至少把结构性错误挡掉：空行/重复/前缀不对。
NAMES=(${(f)"$(<"$NAMES_FILE")"})
(( ${#NAMES} > 0 )) || die "$NAMES_FILE 是空的"
DUP=$(printf '%s\n' "${NAMES[@]}" | sort | uniq -d)
[[ -z "$DUP" ]] || die "名单里有重复项: ${DUP//$'\n'/, }"
for n in "${NAMES[@]}"; do
  [[ "$n" == stat_sys_battery_* ]] || die "名单里有非电池资源: $n"
done

# ---------------------------------------------------------------- 名单拆分
# 这些前缀的图标必须保持原样，不能被覆盖（原因见文件头的「覆盖范围」）。
KEEP_PREFIX=(
  stat_sys_battery_pure_       # 百分比关：普通图标 + 健康充电图标，共 56 个
  stat_sys_battery_virtual_    # 旁路供电的虚拟电池，共 2 个
)

COVER=()   # 要替换成透明矢量的
KEEP=()    # 原样保留的
for n in "${NAMES[@]}"; do
  hit=0
  for p in "${KEEP_PREFIX[@]}"; do
    # 不用 `[[]] && hit=1` 的写法：在 set -e 下，循环体末尾的失败 AND 列表会中止脚本
    if [[ "$n" == "$p"* ]]; then hit=1; fi
  done
  if (( hit )); then KEEP+=("$n"); else COVER+=("$n"); fi
done

(( ${#COVER} > 0 )) || die "拆分后没有要覆盖的资源"
(( ${#COVER} + ${#KEEP} == ${#NAMES} )) \
  || die "拆分后总数对不上：覆盖 ${#COVER} + 保留 ${#KEEP} != 清单 ${#NAMES}"

# 每个保留前缀都必须真的命中，否则说明前缀写错/清单改了却没有对应组，
# 这种情况会静默退化成「全量抹掉」，正是要挡的。
for p in "${KEEP_PREFIX[@]}"; do
  HIT=(${(M)KEEP:#$p*})
  (( ${#HIT} > 0 )) || die "保留前缀 ${p} 一个都没匹配到，检查拼写"
done

# ---------------------------------------------------------------- 清理
# 只删本脚本自己生成的两个目录，且必须在脚本目录内，避免任何误删。
for d in "$SRC" "$OUT"; do
  [[ -n "$d" && "$d" != "/" && "$d" == ./* ]] || die "拒绝删除可疑路径: '$d'"
  if [[ -e "$d" ]]; then rm -rf "$d"; fi
done
mkdir -p "$SRC/res/values" "$SRC/res/drawable" "$OUT"

# ---------------------------------------------------------------- 1) 数值资源
cat > "$SRC/res/values/batttext.xml" <<EOF
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <!-- 目标包原值是 10dp。这里只改字号，不改任何颜色引用 -->
    <dimen name="status_bar_battery_text_size">${TEXT_SIZE}dp</dimen>

    <!--
      覆盖目标包的 style/TextAppearanceBattery（原值：textSize=@dimen 同上、
      textColor=@color/status_bar_clock_color、fontFamily=sans-serif-medium）。

      注意两点：
      * textColor 无法写成 @color/status_bar_clock_color —— RRO 不能跨包引用目标包资源，
        写死在链接期就会失败。这里的 #FFFFFFFF 与那个颜色在浅色下的实测值一致；
        而且运行时代码会用 setTextColor() 覆盖它（见 BatteryMeterView.updateShowPercent），
        所以它只是个兜底值，实际不决定观感。
      * fontFamily 同理会被代码强置 BOLD 覆盖，保留原厂值只为不改变边缘路径。
    -->
    <style name="TextAppearanceBattery">
        <item name="android:textSize">@dimen/status_bar_battery_text_size</item>
        <item name="android:textColor">#FFFFFFFF</item>
        <item name="android:fontFamily">${FONT}</item>
    </style>
</resources>
EOF

# ---------------------------------------------------------------- 2) 透明矢量
# 用同名资源替换掉电池图形本身。只替换 COVER 里的（纯数字那几组），
# KEEP 里的纯图标/虚拟电池保持系统原样；*charge*（充电闪电）从来不在清单里。
for n in "${COVER[@]}"; do
  cat > "$SRC/res/drawable/$n.xml" <<EOF
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="${BOX_W}dp"
    android:height="${BOX_H}dp"
    android:viewportWidth="${BOX_W}"
    android:viewportHeight="${BOX_H}">
    <path android:fillColor="#00000000" android:pathData="M0,0h1v1h-1z" />
</vector>
EOF
done

# ---------------------------------------------------------------- 3) 清单
cat > "$SRC/AndroidManifest.xml" <<EOF
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="${PKG}">
    <overlay
        android:targetPackage="com.android.systemui"
        android:priority="999"
        android:isStatic="${STATIC}" />
    <application android:hasCode="false" android:label="纯数字电量" />
</manifest>
EOF

# ---------------------------------------------------------------- 4) 编译链接
"$BT/aapt2" compile --dir "$SRC/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" \
  -I "$FW" \
  --manifest "$SRC/AndroidManifest.xml" \
  --min-sdk-version 31 --target-sdk-version 36 \
  "$OUT/res.zip"

# ---------------------------------------------------------------- 5) 对齐 + 签名
KEYSTORE=./overlay.keystore
if [[ ! -f "$KEYSTORE" ]]; then
  keytool -genkeypair -keystore "$KEYSTORE" -alias ovl \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android \
    -dname "CN=Y700 Battery Text, O=local, C=CN" >/dev/null 2>&1
fi
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out "$OUT/batttext.apk" "$OUT/aligned.apk"

# ---------------------------------------------------------------- 6) 出厂自检
# 只"看起来成功"是不够的：这里逐项确认产物真的对，任一项不过就中止。
echo "--- 自检 ---"

"$BT/apksigner" verify "$OUT/batttext.apk" >/dev/null 2>&1 \
  || die "签名校验失败"

# 注意 aapt2 的 dump 里每个资源会出现两次（resource 行 + 值行的文件路径），
# 所以只数以 "resource 0x..." 开头的那一行，不能裸 grep 名字。
DUMP=$("$BT/aapt2" dump resources "$OUT/batttext.apk")
GOT=$( print -r -- "$DUMP" | grep -cE '^[[:space:]]+resource 0x[0-9a-f]+ drawable/stat_sys_battery_' || true )
DECL=$(print -r -- "$DUMP" | sed -nE 's/^ *type drawable id=[0-9a-f]+ entryCount=([0-9]+).*/\1/p')
WANT=${#COVER[@]}
(( GOT  == WANT )) || die "矢量数量不符：期望 $WANT，实际 $GOT（有资源没被编进去）"
(( DECL == WANT )) || die "资源表 entryCount 不符：期望 $WANT，实际 ${DECL:-空}"

# 回归测试：保留组必须一个都不在包里。这条正对着 v1.5 的 bug
# （百分比一关，图标和数字同时消失，右上角空一块）。
if print -r -- "$DUMP" | grep -qE 'drawable/(stat_sys_battery_pure_|stat_sys_battery_virtual_)'; then
  die "保留组被误编进包：纯图标/虚拟电池不该出现在覆盖列表里"
fi

MANIFEST=$("$BT/aapt2" dump xmltree --file AndroidManifest.xml "$OUT/batttext.apk")
[[ "$MANIFEST" == *"targetPackage"*"com.android.systemui"* ]] || die "targetPackage 不对"
[[ "$MANIFEST" == *"isStatic"*"${STATIC}"* ]]                  || die "isStatic 不是 ${STATIC}"
print -r -- "$DUMP" | grep -qE '^[[:space:]]+resource 0x[0-9a-f]+ dimen/status_bar_battery_text_size$' \
  || die "字号 dimen 没进包"
print -r -- "$DUMP" | grep -qE '^[[:space:]]+resource 0x[0-9a-f]+ style/TextAppearanceBattery$' \
  || die "样式覆盖没进包"

# ---------------------------------------------------------------- 7) 输出
SHASUM=$(shasum -a 256 "$OUT/batttext.apk" | awk '{print $1}')
print ""
print "OK  $OUT/batttext.apk"
print "    字号        ${TEXT_SIZE}dp"
print "    容器        ${BOX_W} × ${BOX_H} dp（高度实际无效，见文件头说明）"
print "    矢量        ${WANT} 个（清单 ${#NAMES} − 保留 ${#KEEP}）"
print "    isStatic    ${STATIC}"
print "    sha256      ${SHASUM}"
