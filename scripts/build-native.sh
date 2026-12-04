#!/usr/bin/env bash
# Compila a engine tun2socks (hev-socks5-tunnel) com o Android NDK
# e copia as bibliotecas .so para app/src/main/jniLibs.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
HEV_COMMIT="082e77936b5a560388a7cfc1d899646f97408ee0"
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_ROOT:-}}}"
if [ -z "$NDK" ] && [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME/ndk" ]; then
  NDK="$ANDROID_HOME/ndk/$(ls "$ANDROID_HOME/ndk" | sort -V | tail -1)"
fi
[ -x "$NDK/ndk-build" ] || { echo "NDK não encontrado. Defina ANDROID_NDK_HOME."; exit 1; }

mkdir -p "$ROOT/native"
cd "$ROOT/native"
if [ ! -d jni/.git ]; then
  rm -rf jni
  git clone https://github.com/heiher/hev-socks5-tunnel jni
fi
cd jni
git fetch --depth 1 origin "$HEV_COMMIT" 2>/dev/null || true
git checkout -q "$HEV_COMMIT"
git submodule update --init --recursive
cd ..
"$NDK/ndk-build" -j"$(nproc 2>/dev/null || sysctl -n hw.ncpu)" \
  APP_ABI="arm64-v8a armeabi-v7a x86_64"
rm -rf "$ROOT/app/src/main/jniLibs"
mkdir -p "$ROOT/app/src/main/jniLibs"
for abi in arm64-v8a armeabi-v7a x86_64; do
  mkdir -p "$ROOT/app/src/main/jniLibs/$abi"
  cp "libs/$abi/libhev-socks5-tunnel.so" "$ROOT/app/src/main/jniLibs/$abi/"
done
echo "OK: bibliotecas nativas copiadas para app/src/main/jniLibs"
