#!/usr/bin/env bash
# 构建「豆包硬件签名器」APK（用现有软件签名证书签这个工具本身）
set -euo pipefail
ROOT=/root/doubao-agent
SIGN=$ROOT/signer
SDK=/root/android-sdk
PLAT=/root/dl/p33/android-13/android.jar
BT=$SDK/build-tools/35.0.0
APKSIG=$BT/lib/apksigner.jar
AAPT2=/usr/bin/aapt2
ZIPALIGN=/usr/bin/zipalign
BUILD=$ROOT/signer-build
OUT=$BUILD/classes
DEX=$BUILD/dex
GEN=$BUILD/gen

rm -rf "$BUILD"
mkdir -p "$OUT" "$DEX" "$GEN"

echo "== 1. aapt2 link 生成 R.java 与 base.apk"
"$AAPT2" link -o "$BUILD/base.apk" \
  --manifest "$SIGN/AndroidManifest.xml" \
  -I "$PLAT" \
  --min-sdk-version 26 --target-sdk-version 33 \
  --java "$GEN"

echo "== 2. javac 编译（含 apksig 类路径）"
javac -source 8 -target 8 -encoding UTF-8 \
  -classpath "$PLAT:$APKSIG" \
  -Xlint:-options \
  -d "$OUT" \
  $(find "$SIGN/src" "$GEN" -name '*.java')
echo "class 数: $(find "$OUT" -name '*.class' | wc -l)"

echo "== 3. d8 转 dex（含 apksigner.jar 里的 apksig 库）"
"$BT/d8" --release --lib "$PLAT" --min-api 26 \
  --output "$DEX" \
  $(find "$OUT" -name '*.class') "$APKSIG"
ls -lh "$DEX"

echo "== 4. 打包 dex 到 base.apk"
(cd "$BUILD" && zip -q -j base.apk $(ls dex/*.dex))

echo "== 5. zipalign + 用保险库签名"
"$ZIPALIGN" -f 4 "$BUILD/base.apk" "$BUILD/aligned.apk"

VAULT=/root/.doubao-signing
VAULT2=/root/.config/doubao-vault
BLOB="$VAULT/vault.bin"
PASS1="$VAULT/vault.pass"
PASS2="$VAULT2/vault2.pass"
BLOB_SHA="$VAULT/vault.sha256"
UNLOCKER="$VAULT/vault_unlock.py"
UNLOCKER_SHA="$VAULT/helper.sha256"
EXPECTED_CERT_SHA256="a10ca3af856ea7af8396db242f7fdeb99312f000e66fdf44bd87b563fde68c5d"

[ "$(sha256sum "$BLOB" | awk '{print $1}')" = "$(cat "$BLOB_SHA")" ] || { echo "保险库校验失败" >&2; exit 1; }
[ "$(sha256sum "$UNLOCKER" | awk '{print $1}')" = "$(cat "$UNLOCKER_SHA")" ] || { echo "解锁器校验失败" >&2; exit 1; }
umask 077
ulimit -c 0 || true
WORK=$(mktemp -d /tmp/doubao-signer.XXXXXX)
chmod 700 "$WORK"
cleanup() { for f in "$WORK/ks.jks" "$WORK/store.pass" "$WORK/key.pass"; do [ -f "$f" ] && { shred -u "$f" 2>/dev/null || rm -f "$f"; }; done; rm -rf "$WORK"; }
trap cleanup EXIT INT TERM
env -i PATH=/usr/local/bin:/usr/bin:/bin HOME=/root \
  python3 "$UNLOCKER" "$WORK/ks.jks" "$WORK/store.pass" "$WORK/key.pass"

"$BT/apksigner" sign --ks "$WORK/ks.jks" --ks-key-alias doubao \
  --ks-pass "file:$WORK/store.pass" --key-pass "file:$WORK/key.pass" \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$BUILD/doubao-signer.apk" "$BUILD/aligned.apk"

GOT_CERT=$("$BT/apksigner" verify --print-certs "$BUILD/doubao-signer.apk" 2>/dev/null | awk -F': ' '/certificate SHA-256 digest/{print $2; exit}')
[ "$GOT_CERT" = "$EXPECTED_CERT_SHA256" ] || { echo "签名证书指纹异常: $GOT_CERT" >&2; exit 1; }
"$BT/apksigner" verify --verbose "$BUILD/doubao-signer.apk" | head -6
echo "== 完成: $BUILD/doubao-signer.apk"
ls -lh "$BUILD/doubao-signer.apk"
