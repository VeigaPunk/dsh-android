#!/bin/sh
# Cross-compiles Node for Android with its normal V8 and inspector, without npm and with English-only Intl data.
# patches/node.patch is the part of Termux's nodejs-lts patches (github.com/termux/termux-packages) that is not tied to Termux's paths.
# Usage: node.sh <node source> <arm64|x64> <llvm bin dir> <out file>
# Env: HOST_CC, HOST_CXX: a clang 19 or newer for the tools that run during the build.
set -eu
src=$1 arch=$2 llvm=$3 out=$4
here=$(cd "$(dirname "$0")" && pwd)
case $arch in x64) target=x86_64 ;; arm64) target=aarch64 ;; esac
cd "$src"
[ -e .patched ] || patch -s -p1 < "$here/patches/node.patch"
touch .patched
export CC="$llvm/$target-linux-android28-clang" CXX="$llvm/$target-linux-android28-clang++"
export AR="$llvm/llvm-ar" AR_host="$llvm/llvm-ar" LDFLAGS=-static-libstdc++ GYP_DEFINES=host_os=linux
export CC_host="${HOST_CC:-clang}" CXX_host="${HOST_CXX:-clang++}" LINK_host="${HOST_CXX:-clang++}"
./configure --dest-cpu="$arch" --dest-os=android --cross-compiling --ninja \
  --without-npm --without-corepack --with-intl=small-icu --openssl-no-asm
ninja -C out/Release node
"$llvm/llvm-strip" -o "$out" out/Release/node
