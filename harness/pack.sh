#!/bin/sh
# Installs the published DSH release and packs what a phone needs into one tar.
# Usage: pack.sh <node-gyp arch: arm64|x64> <dir with pty.node and system.node> <out.tar>
set -eu
arch=$1 addons=$2 out=$3
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp "$here/package.json" "$here/package-lock.json" "$work/"
cd "$work"
# Android matches none of the desktop packages, so none of their binaries are fetched. sharp then uses its WebAssembly build.
npm ci --ignore-scripts --no-audit --no-fund --os=android --cpu="$arch" --silent --force
cd node_modules

# Not used at run time: type declarations, source maps, sources, documentation and desktop binaries.
# Skills are Markdown that DSH reads, so they stay.
rm -rf @deepseek-ai/*/src .package-lock.json .bin
rm -rf node-pty/third_party node-pty/deps node-pty/src node-pty/prebuilds
find . -type f \( -name '*.map' -o -name '*.ts' -o -name '*.mts' -o -name '*.cts' -o -name '*.md' -o -name '*.i18n.yaml' \) \
  -not -path '*skill*' -delete
find . -type f \( -name '*.dll' -o -name '*.exe' -o -name '*.dylib' -o -name '*-darwin-*.node' \) -delete

# What Android lacks: two native addons, one of them built for every platform but this one, and a path to ripgrep.
mkdir -p "node-pty/prebuilds/android-$arch" "@deepseek-ai/node-addon-system-android-$arch/bin" "@vscode/ripgrep-android-$arch/bin"
cp "$addons/pty.node" "node-pty/prebuilds/android-$arch/"
cp "$addons/system.node" "@deepseek-ai/node-addon-system-android-$arch/bin/"
echo "{\"name\":\"@deepseek-ai/node-addon-system-android-$arch\",\"version\":\"0.0.0\"}" > "@deepseek-ai/node-addon-system-android-$arch/package.json"
echo "{\"name\":\"@vscode/ripgrep-android-$arch\",\"version\":\"0.0.0\"}" > "@vscode/ripgrep-android-$arch/package.json"
printf '#!/system/bin/sh\nexec "$APP_BIN/rg" "$@"\n' > "@vscode/ripgrep-android-$arch/bin/rg"
cp "$here/require-builtin.js" node-addon-require-builtin/lib/index.js
sed -i "s/platform !== 'linux' && platform !== 'darwin'/platform !== 'android' \&\& &/" @deepseek-ai/node-addon-system/lib/flock.js
grep -q "'android'" @deepseek-ai/node-addon-system/lib/flock.js

# The terminal panel looks at processes through /proc, which works the same on Android.
sed -i 's/if (platform === "linux") return new LinuxProcessInspector/if (platform === "linux" || platform === "android") return new LinuxProcessInspector/' @deepseek-ai/dsh-subprocess-local/lib/runner-launch-*.js
grep -q '"android") return new LinuxProcessInspector' @deepseek-ai/dsh-subprocess-local/lib/runner-launch-*.js

cd ..
cp "$here/android.mjs" "$here/android.patch.yml" .
rm package.json package-lock.json
tar --format=ustar --owner=0 --group=0 --numeric-owner --mtime=@0 --sort=name -cf "$out" *
echo "$(find . -type f | wc -l) files, $(du -h "$out" | cut -f1)"
