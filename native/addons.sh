#!/bin/sh
# Builds the two native addons DSH has no Android binary for: node-pty (terminals) and flock (session locks).
# Usage: addons.sh <node source, configured> <dsh source> <package dir with node-pty and node-addon-api> <clang++> <clang> <out dir>
set -eu
node=$1 dsh=$2 packages=$3 cxx=$4 cc=$5 out=$6
flags="-shared -fPIC -Os -fvisibility=hidden -Wl,-z,max-page-size=16384 -Wl,--gc-sections -s -DNAPI_VERSION=8 -DNODE_GYP_MODULE_NAME=addon -I$node/src"
# Android stops an app that makes the close_range system call on versions where it is not on the allowed list.
pty=$(mktemp -d)/pty.cc
sed 's/defined(SYS_close_range)/0/' "$packages/node-pty/src/unix/pty.cc" > "$pty"
$cxx $flags -std=c++17 -fexceptions -DNAPI_CPP_EXCEPTIONS -static-libstdc++ -I"$packages/node-addon-api" "$pty" -o "$out/pty.node"
$cc $flags -std=c11 "$dsh/native/system/packages/entry/src/flock.c" -o "$out/system.node"
