#!/bin/zsh
# ============================================================================
# 构建 com.y700.scc —— TOP监控（控制中心磁贴 + 顶部监控横条）
#
# 依赖（工作区根目录 .build/，不需要 Android Studio / Gradle）：
#   ../.build/build-tools/        aapt2 / d8 / apksigner / zipalign
#   ../.build/platform-36/android.jar
#   ../.build/overlay.keystore   自签密钥（pass: android）
#
# 用法: ./build.sh
# 产物: ./topmon.apk
# ============================================================================
set -euo pipefail
setopt null_glob      # 下面的 jdk-* 通配在没匹配时不要报错
cd "$(dirname "$0")"

BASE=${BASE:-../.build}
BT="$BASE/build-tools"
AJ="$BASE/platform-36/android.jar"
KS="$BASE/overlay.keystore"

die() { print -u2 "错误: $*"; exit 1 }
[[ -x "$BT/aapt2"      ]] || die "找不到 aapt2（$BT）"
[[ -x "$BT/d8"         ]] || die "找不到 d8"
[[ -x "$BT/apksigner"  ]] || die "找不到 apksigner"
[[ -x "$BT/zipalign"   ]] || die "找不到 zipalign"
[[ -f "$AJ"            ]] || die "找不到 $AJ"
[[ -f "$KS"            ]] || die "找不到 $KS"

OUT=./out
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

# ---- JDK 定位（统一规则，全工作区一致）--------------------------------------
# 不要用 $(command -v javac) 兜底：本机它解析到 /usr/bin/javac —— macOS 的系统桩
# （Mach-O universal，与 /usr/bin/java 共 inode）。执行它会反复 exec 自身：状态 R、
# 单核 60~100% CPU、RSS 仅 2MB、CPU time 无限涨、永不返回，构建永久卡住。
# 依次找：仓库自带 JDK -> 用户级 JDK -> 系统级 JDK，全部是真实路径。
JAVAC=""
for j in "$BASE"/jdk-*/Contents/Home/bin/javac "$BASE"/jdk-*/bin/javac \
         "$HOME"/Library/Java/JavaVirtualMachines/*/Contents/Home/bin/javac \
         /Library/Java/JavaVirtualMachines/*/Contents/Home/bin/javac; do
  [[ -x "$j" ]] && JAVAC="$j" && break
done
[[ -n "$JAVAC" ]] || die "找不到真实 JDK 的 javac（不要用 /usr/bin/javac，本机它是会卡住的 shim）"
# aapt2/d8/apksigner 这些脚本内部也要 java，一起把 PATH 指过去
export JAVA_HOME=$(cd "$(dirname "$JAVAC")/.." && pwd)
export PATH="$JAVA_HOME/bin:$PATH"
print -- "javac: $JAVAC"

print -- "--- 1/6 编译资源 ---"
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"

print -- "--- 2/6 链接 ---"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$AJ" \
  --manifest AndroidManifest.xml \
  --min-sdk-version 34 --target-sdk-version 36 \
  --version-code 32 --version-name 4.1 \
  --java "$OUT/gen" "$OUT/res.zip"

print -- "--- 3/6 编译 Java ---"
find src "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
"$JAVAC" -encoding UTF-8 --release 8 -classpath "$AJ" \
  -d "$OUT/classes" @"$OUT/sources.txt" 2>&1 \
  | grep -v -E 'bootstrap class path|source value 8|target value 8|警告|warning' || true
[[ -n "$(find "$OUT/classes" -name '*.class' -print -quit)" ]] || die "javac 没产出 class"

print -- "--- 4/6 dex ---"
find "$OUT/classes" -name '*.class' > "$OUT/classlist.txt"
"$BT/d8" --lib "$AJ" --min-api 34 --output "$OUT/dex" @"$OUT/classlist.txt"

print -- "--- 5/6 打包 ---"
cp "$OUT/base.apk" "$OUT/app.apk"
( cd "$OUT" && zip -q -j app.apk dex/classes.dex )

print -- "--- 6/6 对齐 + 签名 ---"
"$BT/zipalign" -f 4 "$OUT/app.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out ./topmon.apk "$OUT/aligned.apk"

print -- ""
print -- "--- 自检 ---"
"$BT/apksigner" verify ./topmon.apk && print -- "签名校验: OK"
"$BT/aapt2" dump badging ./topmon.apk | grep -E "^package:|launchable-activity|sdkVersion"
print -- "产物: $(pwd)/topmon.apk  $(stat -f%z ./topmon.apk) bytes"
