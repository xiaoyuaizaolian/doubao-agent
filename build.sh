#!/usr/bin/env bash
# 构建「豆包 Agent」APK：Go 网关交叉编译到 jniLibs + Java 编译 + 手动打包/签名
set -euo pipefail

ROOT=/root/doubao-agent
SDK=/root/android-sdk
PLAT=/root/dl/p33/android-13/android.jar
BT=$SDK/build-tools/35.0.0
AAPT2=/usr/bin/aapt2
ZIPALIGN=/usr/bin/zipalign
APP=$ROOT/android
SRC=$APP/app/src/main
JAVA_SRC=$SRC/java
JNI=$SRC/jniLibs/arm64-v8a
RES=$SRC/res
BUILD=$ROOT/build
OUT=$BUILD/classes
DEX=$BUILD/dex
GEN=$BUILD/gen

rm -rf "$BUILD"
mkdir -p "$OUT" "$DEX" "$GEN" "$JNI" "$SRC/res/mipmap-xxxhdpi"

echo "== 1. 交叉编译 Go 网关 (android/arm64)"
(cd "$ROOT/gateway" && GOOS=android GOARCH=arm64 CGO_ENABLED=0 \
  go build -trimpath -ldflags "-s -w" -o "$JNI/libdoubao2api.so" .)
ls -lh "$JNI/libdoubao2api.so"

echo "== 2. aapt2 编译资源并生成 R.java"
"$AAPT2" compile --dir "$RES" -o "$BUILD/res.zip"
"$AAPT2" link -o "$BUILD/base.apk" \
  --manifest "$SRC/AndroidManifest.xml" \
  -I "$PLAT" \
  --min-sdk-version 26 --target-sdk-version 33 \
  --java "$GEN" \
  "$BUILD/res.zip"

echo "== 3. javac 编译 Java 源码"
javac -source 8 -target 8 -encoding UTF-8 \
  -classpath "$PLAT" \
  -Xlint:-options \
  -d "$OUT" \
  $(find "$JAVA_SRC" "$GEN" -name '*.java')
echo "class 数: $(find "$OUT" -name '*.class' | wc -l)"

echo "== 4. d8 转 dex"
"$BT/d8" --release --lib "$PLAT" --min-api 26 \
  --output "$DEX" $(find "$OUT" -name '*.class')
ls -lh "$DEX"

echo "== 5. 打包 classes.dex 与 lib"
cp "$DEX/classes.dex" "$BUILD/classes.dex"
mkdir -p "$BUILD/lib/arm64-v8a"
cp "$JNI/libdoubao2api.so" "$BUILD/lib/arm64-v8a/libdoubao2api.so"
(cd "$BUILD" && zip -q -j base.apk classes.dex && zip -q -r base.apk lib)

echo "== 6. zipalign + 签名"
"$ZIPALIGN" -f 4 "$BUILD/base.apk" "$BUILD/aligned.apk"
# 供手机硬件签名器使用的未签名包
if [ -d /sdcard/Download/DSH-Go ]; then
  cp "$BUILD/aligned.apk" /sdcard/Download/DSH-Go/unsigned.apk
  echo "未签名包已复制: /sdcard/Download/DSH-Go/unsigned.apk"
fi

# ---- 签名保险库 v2：双层 AES-256-GCM + scrypt，构建时解密、用完即毁 ----
VAULT=/root/.doubao-signing
VAULT2=/root/.config/doubao-vault
BLOB="$VAULT/vault.bin"
PASS1="$VAULT/vault.pass"
PASS2="$VAULT2/vault2.pass"
BLOB_SHA="$VAULT/vault.sha256"
UNLOCKER="$VAULT/vault_unlock.py"
UNLOCKER_SHA="$VAULT/helper.sha256"
EXPECTED_CERT_SHA256="a10ca3af856ea7af8396db242f7fdeb99312f000e66fdf44bd87b563fde68c5d"

for f in "$BLOB" "$PASS1" "$PASS2" "$BLOB_SHA" "$UNLOCKER" "$UNLOCKER_SHA"; do
  [ -f "$f" ] || { echo "缺少签名保险库文件: $f（绝不自动生成新钥匙）" >&2; exit 1; }
done
check_dir() {
  m=$(stat -c %a "$1")
  case "$m" in 500|700) ;; *) echo "保险库目录权限过宽: $1 ($m)" >&2; exit 1;; esac
}
check_ro_file() {
  m=$(stat -c %a "$1")
  case "$m" in 400|500|600) ;; *) echo "保险库文件权限过宽: $1 ($m)" >&2; exit 1;; esac
}
check_dir "$VAULT"; check_dir "$VAULT2"
for f in "$BLOB" "$PASS1" "$PASS2" "$BLOB_SHA" "$UNLOCKER_SHA"; do check_ro_file "$f"; done
m=$(stat -c %a "$UNLOCKER")
case "$m" in 500|700) ;; *) echo "解锁器权限异常: $UNLOCKER ($m)" >&2; exit 1;; esac

[ "$(sha256sum "$BLOB" | awk '{print $1}')" = "$(cat "$BLOB_SHA")" ] || { echo "保险库完整性校验失败" >&2; exit 1; }
[ "$(sha256sum "$UNLOCKER" | awk '{print $1}')" = "$(cat "$UNLOCKER_SHA")" ] || { echo "解锁器完整性校验失败" >&2; exit 1; }
FOUND=$(find "$ROOT" -maxdepth 2 -name '*.jks' -print -quit)
if [ -n "$FOUND" ]; then echo "项目目录发现明文 jks: $FOUND" >&2; exit 1; fi

ulimit -c 0 || true
umask 077
WORK=$(mktemp -d /tmp/doubao-sign.XXXXXX)
chmod 700 "$WORK"
cleanup_ks() {
  for f in "$WORK/ks.jks" "$WORK/store.pass" "$WORK/key.pass"; do
    [ -f "$f" ] && { shred -u "$f" 2>/dev/null || rm -f "$f"; }
  done
  rm -rf "$WORK"
}
trap cleanup_ks EXIT INT TERM

env -i PATH=/usr/local/bin:/usr/bin:/bin HOME=/root \
  python3 "$UNLOCKER" "$WORK/ks.jks" "$WORK/store.pass" "$WORK/key.pass"

"$BT/apksigner" sign --ks "$WORK/ks.jks" --ks-key-alias doubao \
  --ks-pass "file:$WORK/store.pass" --key-pass "file:$WORK/key.pass" \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$BUILD/doubao-agent.apk" "$BUILD/aligned.apk"

GOT_CERT=$("$BT/apksigner" verify --print-certs "$BUILD/doubao-agent.apk" 2>/dev/null | awk -F': ' '/certificate SHA-256 digest/{print $2; exit}')
if [ "$GOT_CERT" != "$EXPECTED_CERT_SHA256" ]; then
  echo "签名证书指纹不符！期望 $EXPECTED_CERT_SHA256，实际 $GOT_CERT" >&2
  exit 1
fi
"$BT/apksigner" verify --verbose "$BUILD/doubao-agent.apk" | head -8

APK_SHA=$(sha256sum "$BUILD/doubao-agent.apk" | awk '{print $1}')
printf '%s signed apk_sha256=%s cert_sha256=%s\n' \
  "$(date '+%Y-%m-%d %H:%M:%S')" "$APK_SHA" "$GOT_CERT" \
  >> "$VAULT/audit.log" 2>/dev/null || true

echo "== 完成: $BUILD/doubao-agent.apk"
ls -lh "$BUILD/doubao-agent.apk"
