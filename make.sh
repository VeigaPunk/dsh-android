#!/bin/sh
# Builds everything from source: Node, bash, git, ripgrep and DSH's native addons for Android, then the signed APK.
# Needs: Android SDK with NDK, JDK 11+, clang 19+, ninja, python3, Rust with the Android target, Node 24 with npm, and network access.
# Usage: make.sh [arm64|x64]
# Env: ANDROID_HOME, KEYSTORE, KEYSTORE_PASSWORD_FILE, optionally HOST_CC and HOST_CXX
set -eu
DSH=0.3.0-rc.4 NODE=24.24.0 BASH=5.3 GIT=2.98.0 RIPGREP=15.1.0 NDK=29.0.14206865 VERSION_CODE=30401
here=$(cd "$(dirname "$0")" && pwd)
arch=${1:-arm64}
case $arch in
  arm64) abi=arm64-v8a triple=aarch64-linux-android ;;
  x64) abi=x86_64 triple=x86_64-linux-android ;;
esac
llvm=$ANDROID_HOME/ndk/$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
src=$here/build/src bins=$here/build/$arch
mkdir -p "$src" "$bins"
fetch() { [ -d "$src/$1" ] || git clone -q --depth 1 -b "$3" "https://github.com/$2" "$src/$1"; }
fetch dsh deepseek-ai/deepseek-harness "dsh-v$DSH"
fetch git git/git "v$GIT"
fetch ripgrep BurntSushi/ripgrep "$RIPGREP"
fetch "node-$arch" nodejs/node "v$NODE"

sh "$here/native/node.sh" "$src/node-$arch" "$arch" "$llvm" "$bins/node"
sh "$here/native/git.sh" "$src/git" "${triple}28" "$llvm" "$bins/git"

# Bash and its official patches 1 to 15, as Ubuntu mirrors them.
rm -rf "$src/bash" && mkdir "$src/bash"
(
  cd "$src/bash"
  ubuntu=https://archive.ubuntu.com/ubuntu/pool/main/b/bash
  curl -fsS "$ubuntu/bash_$BASH.orig.tar.xz" | tar xJ --strip-components=1
  curl -fsS "$ubuntu/bash_$BASH-4ubuntu1.debian.tar.xz" | tar xJ
  for patch in debian/patches/bash53-0*.diff "$here/native/patches/bash.patch"; do patch -s -p1 < "$patch"; done
)
sh "$here/native/bash.sh" "$src/bash" "$triple" "$llvm" "$bins/bash"

(
  cd "$src/ripgrep"
  linker=CARGO_TARGET_$(echo "$triple" | tr a-z- A-Z_)_LINKER
  env "$linker=$llvm/${triple}28-clang" RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384" \
    CARGO_PROFILE_RELEASE_PANIC=abort CARGO_PROFILE_RELEASE_STRIP=symbols \
    cargo build -q --release --target "$triple"
  cp "target/$triple/release/rg" "$bins/rg"
)

"$llvm/${triple}28-clang" -shared -fPIC -Os -Wall -s -Wl,-z,max-page-size=16384 "$here/native/compat.c" -o "$bins/compat"
npm install --silent --no-save --ignore-scripts --prefix "$here/build/addons" node-pty@"$(
  node -p 'require(process.argv[1]).packages["node_modules/node-pty"].version' "$here/harness/package-lock.json"
)"
sh "$here/native/addons.sh" "$src/node-$arch" "$src/dsh" "$here/build/addons/node_modules" \
  "$llvm/${triple}28-clang++" "$llvm/${triple}28-clang" "$bins"
sh "$here/harness/pack.sh" "$arch" "$bins" "$bins/dsh.tar"

export VERSION_NAME=$DSH VERSION_CODE
sh "$here/build.sh" "$abi" "$bins" "$here/build/dsh-$DSH-$abi.apk"
