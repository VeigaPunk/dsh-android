#!/bin/sh
# Builds git for Android from its own source. Usage: git.sh <git-src> <triple> <ndk-llvm-bin> <out>
# No curl, OpenSSL, Perl or Python: HTTPS is handled by git-remote-https on Node.
set -e
# bionic has no pthread_setcancelstate; git only uses it to postpone cancellation it never requests.
cd "$1"
make clean >/dev/null 2>&1 || true
make -j"$(nproc)" CC="$3/$2-clang" AR="$3/llvm-ar" STRIP="$3/llvm-strip" \
  uname_S=Linux uname_M=android uname_O= uname_R= \
  CFLAGS="-Os -flto -ffunction-sections -fdata-sections '-Dpthread_setcancelstate(s,o)=0'" \
  LDFLAGS="-flto -Wl,--gc-sections -Wl,-z,max-page-size=16384" \
  NO_OPENSSL=1 NO_CURL=1 NO_EXPAT=1 NO_GETTEXT=1 NO_PERL=1 NO_PYTHON=1 NO_TCLTK=1 NO_ICONV=1 NO_NSEC=1 NO_RUST=1 \
  NO_INSTALL_HARDLINKS=1 HAVE_SYNC_FILE_RANGE= NEEDS_LIBRT= PTHREAD_LIBS= CSPRNG_METHOD=arc4random \
  RUNTIME_PREFIX= prefix=/data/local SHELL_PATH=/bin/sh DEFAULT_PAGER=cat DEFAULT_EDITOR=vi git
"$3/llvm-strip" -o "$4" git
