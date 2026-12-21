#!/bin/zsh
# 无 Gradle 构建：javac -> d8 -> aapt2 link -> 塞 dex/META-INF -> apksigner
# 工具链在工作区根目录 .build/（本机 JDK：系统 Microsoft OpenJDK 17）
set -euo pipefail
setopt null_glob
cd "$(dirname "$0")"

BASE=${BASE:-../../.build}
BT="$BASE/build-tools"
AJ="$BASE/platform-36/android.jar"
LIBS="./libs"
OUT="./build"
KS="./y700mon.jks"
VERSION_CODE=27
VERSION_NAME=0.5.4
APK_NAME="y700-mon-${VERSION_NAME}.apk"

die() { print -u2 "错误: $*"; exit 1 }

# javac 优先用仓库自带 JDK，其次系统 JDK 的显式路径。
# 禁止回退到 $(command -v javac)：本机它解析到 /usr/bin/javac —— macOS 的系统桩
# （Mach-O universal，与 /usr/bin/java 共 inode）。执行它会反复 exec 自身：状态 R、
# 单核 60~100% CPU、RSS 仅 2MB、CPU time 无限涨、永不返回，构建永久卡住。
JAVAC=""
for j in "$BASE"/jdk-*/Contents/Home/bin/javac "$BASE"/jdk-*/bin/javac \
         "$HOME"/Library/Java/JavaVirtualMachines/*/Contents/Home/bin/javac \
         /Library/Java/JavaVirtualMachines/*/Contents/Home/bin/javac; do
  [[ -x "$j" ]] && JAVAC="$j" && break
done
[[ -n "$JAVAC" ]] || die "找不到真实 JDK 的 javac（不要用 /usr/bin/javac，本机它是个会卡住的 shim）"
export JAVA_HOME=$(cd "$(dirname "$JAVAC")/.." && pwd)
export PATH="$JAVA_HOME/bin:$PATH"

[[ -x "$BT/aapt2" ]] || die "找不到 aapt2（$BT）"
[[ -x "$BT/d8" ]] || die "找不到 d8"
[[ -f "$AJ" ]] || die "找不到 $AJ"
[[ -f "$LIBS/libxposed-api-102.0.0.jar" ]] || die "找不到 libxposed-api-102.0.0.jar"
print -- "javac: $JAVAC"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

CLANG=${CLANG:-/Library/Developer/CommandLineTools/usr/bin/clang}
LLD="$BT/lld-bin/lld"
[[ -x "$CLANG" ]] || die "找不到 clang: $CLANG"
[[ -x "$LLD" ]] || die "找不到 lld: $LLD"

print -- "--- 0/5 编译 JNI (kgslfix) ---"
mkdir -p "$OUT/lib"
"$CLANG" --target=aarch64-linux-android21 -fPIC -O2 -fno-stack-protector -fno-builtin -nostdlib \
  -c jni/kgslfix.c -o "$OUT/kgslfix.o"
"$LLD" -flavor gnu -shared -o "$OUT/lib/liby700kgsl.so" "$OUT/kgslfix.o"

print -- "--- 1/5 编译 Java ---"
find src -name '*.java' > "$OUT/sources.txt"
"$JAVAC" -encoding UTF-8 --release 8 -nowarn \
  -classpath "$AJ:$LIBS/libxposed-api-102.0.0.jar" \
  -d "$OUT/classes" @"$OUT/sources.txt"

print -- "--- 2/5 dex ---"
find "$OUT/classes" -name '*.class' > "$OUT/classlist.txt"
"$BT/d8" --lib "$AJ" --min-api 26 --output "$OUT/dex" @"$OUT/classlist.txt"

print -- "--- 3/5 编译资源 + 打空壳 APK ---"
# 自有图标（res/drawable/*.xml）必须走 aapt2 compile -> link，
# 否则 resources.arsc 里没有这条，宿主进程 getDrawable 拿到的是 0。
FLATS=()
if [[ -d res ]]; then
  mkdir -p "$OUT/flat"
  "$BT/aapt2" compile -o "$OUT/flat" res/drawable/*.xml
  FLATS=("$OUT"/flat/*.flat)
  print -- "    资源: ${#FLATS[@]} 个 drawable"
fi
"$BT/aapt2" link -o "$OUT/base.apk" \
  --manifest AndroidManifest.xml -I "$AJ" \
  --min-sdk-version 26 --target-sdk-version 36 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  "${FLATS[@]}"

print -- "--- 4/5 塞 dex 与 META-INF ---"
# 用 python 写 zip 条目：路径要精确是 classes.dex 与 META-INF/xposed/*，
# 老写法依赖子 shell 的 cd，在本机会被沙箱拦住。
python3 - "$OUT/base.apk" "$OUT/dex/classes.dex" resources "$OUT/lib/liby700kgsl.so" <<'PY'
import os
import sys
import zipfile

apk, dex, res_dir, so = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
    z.write(so, "lib/arm64-v8a/liby700kgsl.so")
    for root, _dirs, files in os.walk(res_dir):
        for f in files:
            p = os.path.join(root, f)
            z.write(p, os.path.relpath(p, res_dir))
PY

print -- "--- 5/5 签名 ---"
if [[ ! -f "$KS" ]]; then
  keytool -genkeypair -keystore "$KS" -alias y700mon \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass y700mon -keypass y700mon \
    -dname "CN=y700-mon, OU=dev, O=local, L=CN, ST=CN, C=CN" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" \
  --ks-pass pass:y700mon --key-pass pass:y700mon \
  --out "$OUT/$APK_NAME" "$OUT/base.apk"

print -- ""
"$BT/apksigner" verify "$OUT/$APK_NAME" && print -- "签名校验: OK"
"$BT/aapt2" dump badging "$OUT/$APK_NAME" | grep -E "^package:"
ls -lh "$OUT/$APK_NAME"
print -- "产物: $(pwd)/$OUT/$APK_NAME"
