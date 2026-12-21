#!/usr/bin/env bash
# Rebuild the pinned Android ARM64 inputs; no APK, key or private binary upload required.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 21}"
: "${ANDROID_HOME:?Set ANDROID_HOME to your licensed Android SDK}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
export PATH="$JAVA_HOME/bin:${GOBIN:-${GOPATH:-$HOME/go}/bin}:$PATH"
export GOMAXPROCS="${GOMAXPROCS:-1}" GOFLAGS="${GOFLAGS:--p=1}" GOMEMLIMIT="${GOMEMLIMIT:-1400MiB}" GOGC="${GOGC:-30}"
WORK="${TO_NATIVE_WORK:-${XDG_CACHE_HOME:-$HOME/.cache}/toclient-v33-natives}"
mkdir -p "$WORK" app/src/main/jniLibs/arm64-v8a
for tool in go git curl tar unzip zip python3 make patch perl readelf sha256sum; do command -v "$tool" >/dev/null || { echo "Missing tool: $tool" >&2; exit 2; }; done
[[ -x "$ANDROID_NDK_HOME/ndk-build" ]] || { echo 'Install ndk;28.2.13676358 first.' >&2; exit 2; }

# Seven immutable commits in core-sources.txt (ZedSecure-Cores v3.3.0 / 67760a4).
bash tools/fetch-cores.sh vendor/AndroidLibXrayLite vendor/xray-core vendor/qpack-patched \
  reference/sing-openvpn reference/MasterDnsVPN reference/vaydns reference/amneziawg-go
GOTOOLCHAIN=go1.27.5 go install golang.org/x/mobile/cmd/gomobile@47699113848a
GOTOOLCHAIN=go1.27.5 go install golang.org/x/mobile/cmd/gobind@47699113848a
gomobile init
TARGETS=android/arm64 bash tools/build-zedcore.sh

# ZepTun v1.1.3 (TUN engine for v3.3.0)
curl -fL --retry 3 https://github.com/Noisemux/zeptun/releases/download/v1.1.3/zeptun-android-jniLibs.zip -o "$WORK/zeptun.zip"
echo '2222aaaf81a442ef6123f9c80b63ab004884552816849098c898bf1b72b8cdb5  '"$WORK/zeptun.zip" | sha256sum -c -
unzip -qo "$WORK/zeptun.zip" -d "$WORK/zeptun"
cp "$WORK/zeptun/jniLibs/arm64-v8a/"*.so app/src/main/jniLibs/arm64-v8a/

# Hev-Socks5-Tunnel 2.20.0 + v3.3.0 FlowGuard & fixes patches
rm -rf "$WORK/hev"
mkdir -p "$WORK/hev"
git clone --depth 1 --branch 2.20.0 --recursive https://github.com/heiher/hev-socks5-tunnel "$WORK/hev/jni"
[[ "$(git -C "$WORK/hev/jni" rev-parse HEAD)" == "75dbc1e9ace6c70d3d1b94df7c283efe1de7effc" ]] || { echo 'Unexpected Hev revision' >&2; exit 2; }
git -C "$WORK/hev/jni" apply "$ROOT/tools/patches/hev-2.21-fixes.patch" "$ROOT/tools/patches/hev-flow-guard.patch"
"$ANDROID_NDK_HOME/ndk-build" -C "$WORK/hev" -j"${JOBS:-2}" APP_ABI=arm64-v8a APP_MODULES=hev-socks5-tunnel APP_PLATFORM=android-24
cp "$WORK/hev/libs/arm64-v8a/libhev-socks5-tunnel.so" app/src/main/jniLibs/arm64-v8a/
readelf --dyn-syms -W app/src/main/jniLibs/arm64-v8a/libhev-socks5-tunnel.so | grep -w JNI_OnLoad
grep -aq 'TProxyAllowFlow' app/src/main/jniLibs/arm64-v8a/libhev-socks5-tunnel.so
grep -aq 'TProxyHasFlowCheck' app/src/main/jniLibs/arm64-v8a/libhev-socks5-tunnel.so

# Official AmneziaWG-Android Go+JNI core (libwg-go.so) from reference/amneziawg-go
export CGO_ENABLED=1 CC="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android24-clang" GOOS=android GOARCH=arm64
(
  cd "$ROOT/tools/amneziawg"
  GOTOOLCHAIN=go1.27.5 go build -mod=mod -tags linux -trimpath -buildvcs=false \
    -ldflags="-X github.com/amnezia-vpn/amneziawg-go/v3/ipc.socketDirectory=/data/data/com.toclient.android/cache/amneziawg -s -w -buildid= -extldflags=-Wl,-z,max-page-size=16384,-z,common-page-size=16384" \
    -o "$ROOT/app/src/main/jniLibs/arm64-v8a/libwg-go.so" -buildmode c-shared .
)
readelf --dyn-syms -W app/src/main/jniLibs/arm64-v8a/libwg-go.so | grep -w Java_org_amnezia_awg_GoBackend_awgTurnOn

python3 - <<'PY'
from pathlib import Path
import zipfile
folder=Path('app/src/main/jniLibs/arm64-v8a')
required=['libhev-socks5-tunnel.so','libzeptun.so','libzeptun-jni.so','libwg-go.so']
for name in required:
 p=folder/name
 assert p.is_file() and p.read_bytes()[:4]==b'\x7fELF',str(p)
with zipfile.ZipFile('app/libs/zedcore.aar') as z:
 assert 'classes.jar' in z.namelist() and 'jni/arm64-v8a/libgojni.so' in z.namelist()
print('All pinned ARM64 core inputs (ZedSecure v3.3.0 + AmneziaWG) are ready.')
PY

