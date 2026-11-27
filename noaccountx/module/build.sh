#!/bin/zsh
# 无 Gradle 构建：javac -> d8 -> aapt2 link -> 塞 dex/META-INF -> zipalign -> apksigner
# 工具链取工作区根的 ../../.build（build-tools 35.0.0 + platform-36/android.jar）
set -euo pipefail
setopt null_glob
cd "$(dirname "$0")"

BASE=${BASE:-../../.build}
BT="$BASE/build-tools"
AJ="$BASE/platform-36/android.jar"
LIBS="./libs"
OUT="./build"
KS="./noaccountx.jks"
VERSION_CODE=1
VERSION_NAME=0.1
APK_NAME="y700-noaccountx-${VERSION_NAME}.apk"

die() { print -u2 "错误: $*"; exit 1 }

JAVAC=""
for j in "$BASE"/jdk-*/Contents/Home/bin/javac "$BASE"/jdk-*/bin/javac \
         "$HOME"/Library/Java/JavaVirtualMachines/*/Contents/Home/bin/javac \
         /Library/Java/JavaVirtualMachines/*/Contents/Home/bin/javac; do
  [[ -x "$j" ]] && JAVAC="$j" && break
done
[[ -n "$JAVAC" ]] || die "找不到真实 JDK 的 javac（不要用 /usr/bin/javac，本机它是会卡住的 shim）"
export JAVA_HOME=$(cd "$(dirname "$JAVAC")/.." && pwd)
export PATH="$JAVA_HOME/bin:$PATH"

[[ -x "$BT/aapt2" ]] || die "找不到 aapt2（$BT）"
[[ -x "$BT/d8" ]] || die "找不到 d8"
[[ -f "$AJ" ]] || die "找不到 $AJ"
[[ -f "$LIBS/libxposed-api-102.0.0.jar" ]] || die "找不到 libxposed-api-102.0.0.jar"
print -- "javac: $JAVAC"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

print -- "--- 1/6 编译 Java ---"
find src -name '*.java' > "$OUT/sources.txt"
"$JAVAC" -encoding UTF-8 --release 8 -nowarn \
  -classpath "$AJ:$LIBS/libxposed-api-102.0.0.jar" \
  -d "$OUT/classes" @"$OUT/sources.txt"

print -- "--- 2/6 dex ---"
find "$OUT/classes" -name '*.class' > "$OUT/classlist.txt"
"$BT/d8" --lib "$AJ" --min-api 26 --output "$OUT/dex" @"$OUT/classlist.txt"

print -- "--- 3/6 打空壳 APK ---"
"$BT/aapt2" link -o "$OUT/base.apk" \
  --manifest AndroidManifest.xml -I "$AJ" \
  --min-sdk-version 26 --target-sdk-version 36 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME"

print -- "--- 4/6 塞 dex 与 META-INF ---"
python3 - "$OUT/base.apk" "$OUT/dex/classes.dex" resources <<'PY'
import os
import sys
import zipfile

apk, dex, res_dir = sys.argv[1], sys.argv[2], sys.argv[3]
with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
    for root, _dirs, files in os.walk(res_dir):
        for f in files:
            p = os.path.join(root, f)
            z.write(p, os.path.relpath(p, res_dir))
PY

print -- "--- 5/6 对齐 ---"
"$BT/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"

print -- "--- 6/6 签名 ---"
if [[ ! -f "$KS" ]]; then
  keytool -genkeypair -keystore "$KS" -alias noacct \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass noaccount -keypass noaccount \
    -dname "CN=y700-noaccountx, OU=dev, O=local, L=CN, ST=CN, C=CN" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" \
  --ks-pass pass:noaccount --key-pass pass:noaccount \
  --out "$OUT/$APK_NAME" "$OUT/aligned.apk"

print -- ""
"$BT/apksigner" verify "$OUT/$APK_NAME" && print -- "签名校验: OK"
"$BT/aapt2" dump badging "$OUT/$APK_NAME" | grep -E "^package:"
unzip -l "$OUT/$APK_NAME" | grep -E "classes.dex|META-INF/xposed"

# 只留最终产物，中间件清掉（下次构建会重新生成）
rm -rf "$OUT/classes" "$OUT/dex" "$OUT/base.apk" "$OUT/aligned.apk" \
       "$OUT/sources.txt" "$OUT/classlist.txt" "$OUT"/*.idsig

ls -lh "$OUT/$APK_NAME"
print -- "产物: $(pwd)/$OUT/$APK_NAME"
