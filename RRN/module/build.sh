#!/bin/zsh
# 免 Gradle 构建：javac -> d8 -> aapt2 link -> zipalign -> apksigner
set -euo pipefail
setopt null_glob      # jdk-* 通配无匹配时不要报错

ROOT="$(cd "$(dirname "$0")" && pwd)"
# 工具链在工作区根目录 .build/（本脚本在 <repo>/RRN/module）
TOOL="$(cd "$ROOT/../.." && pwd)/.build"
ANDROID_JAR="$TOOL/platform-36/android.jar"
BT="$TOOL/build-tools"
BTM="$TOOL/build-tools"
LIBS="$ROOT/libs"
OUT="$ROOT/build"
APK_NAME="y700-rrn-0.1.apk"

# ---- JDK 定位（统一规则，全工作区一致）--------------------------------------
# 不要用 $(command -v javac) 兜底：本机它解析到 /usr/bin/javac —— macOS 的系统桩
# （Mach-O universal，与 /usr/bin/java 共 inode）。执行它会反复 exec 自身：状态 R、
# 单核 60~100% CPU、RSS 仅 2MB、CPU time 无限涨、永不返回，构建永久卡住。
# 依次找：仓库自带 JDK -> 用户级 JDK -> 系统级 JDK，全部是真实路径。
JAVAC=""
for j in "$TOOL"/jdk-*/Contents/Home/bin/javac "$TOOL"/jdk-*/bin/javac \
         "$HOME"/Library/Java/JavaVirtualMachines/*/Contents/Home/bin/javac \
         /Library/Java/JavaVirtualMachines/*/Contents/Home/bin/javac; do
  [[ -x "$j" ]] && JAVAC="$j" && break
done
[[ -n "$JAVAC" ]] || { print -u2 "错误: 找不到真实 JDK 的 javac（不要用 /usr/bin/javac，本机它是会卡住的 shim）"; exit 1 }
export JAVA_HOME=$(cd "$(dirname "$JAVAC")/.." && pwd)
export PATH="$JAVA_HOME/bin:$PATH"
print -- "javac: $JAVAC"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

"$JAVAC" -encoding UTF-8 -source 8 -target 8 -Xlint:-options \
  -classpath "$ANDROID_JAR:$LIBS/libxposed-api-102.0.0.jar:$LIBS/androidx-preference-1.2.1.jar" \
  -d "$OUT/classes" \
  $(find "$ROOT/src" -name '*.java')

java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --lib "$ANDROID_JAR" --min-api 26 \
  --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

"$BTM/aapt2" link -o "$OUT/base.apk" \
  --manifest "$ROOT/AndroidManifest.xml" \
  -I "$ANDROID_JAR" \
  --min-sdk-version 26 --target-sdk-version 36 \
  --version-code 1 --version-name 0.1

cp "$OUT/dex/classes.dex" "$OUT/classes.dex"
(cd "$OUT" && zip -q base.apk classes.dex)
(cd "$ROOT/resources" && zip -q -r "$OUT/base.apk" META-INF)

# keystore 必须放在 build 目录外，否则每次 clean 都换签名，adb install -r 会失败
KEYSTORE="$ROOT/y700.jks"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -alias y700 \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass y700rrn -keypass y700rrn \
    -dname "CN=y700-rrn, OU=dev, O=local, L=CN, ST=CN, C=CN" >/dev/null 2>&1
fi

"$BTM/apksigner" sign --ks "$KEYSTORE" \
  --ks-pass pass:y700rrn --key-pass pass:y700rrn \
  --out "$OUT/$APK_NAME" "$OUT/base.apk"

"$BTM/apksigner" verify --print-certs "$OUT/$APK_NAME" | head -3
ls -lh "$OUT/$APK_NAME"
echo "OK -> $OUT/$APK_NAME"
