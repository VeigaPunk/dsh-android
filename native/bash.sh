#!/bin/sh
# Builds bash for Android.
# Usage: bash.sh <patched bash source> <target, such as aarch64-linux-android> <llvm bin dir> <out file>
set -eu
src=$1 target=$2 llvm=$3 out=$4
cd "$src"
./configure --host="$target" --build=x86_64-linux-gnu \
  --without-bash-malloc --enable-multibyte --enable-progcomp --disable-nls \
  bash_cv_job_control_missing=present bash_cv_sys_siglist=yes bash_cv_func_sigsetjmp=present bash_cv_unusable_rtsigs=no \
  ac_cv_func_mbsnrtowcs=no bash_cv_dev_fd=whacky bash_cv_getcwd_malloc=yes \
  CC="$llvm/${target}28-clang" AR="$llvm/llvm-ar" RANLIB="$llvm/llvm-ranlib" CC_FOR_BUILD=cc \
  CFLAGS=-Os LDFLAGS=-Wl,-z,max-page-size=16384 > /dev/null
make -s bash
"$llvm/llvm-strip" -o "$out" bash
