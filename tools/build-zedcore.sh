#!/usr/bin/env bash
set -e -u -x

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export GOTOOLCHAIN=go1.27.5
export PATH="$HOME/go/bin:$PATH"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
ANDROID_API=24

pick_newest() { ls -d "$1"/*/ 2>/dev/null | sort -V | tail -1 | sed 's:/*$::'; }

export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$(pick_newest "$ANDROID_HOME/ndk")}"
[ -d "$ANDROID_NDK_HOME" ] || { echo "no NDK under $ANDROID_HOME/ndk" >&2; exit 1; }

if [ -z "${JAVA_HOME:-}" ] || [ ! -x "${JAVA_HOME:-}/bin/javac" ]; then
  for candidate in \
      /usr/lib/jvm/java-21-openjdk /usr/lib64/jvm/java-21-openjdk \
      /usr/lib/jvm/java-17-openjdk /usr/lib64/jvm/java-17-openjdk \
      $(ls -d "$HOME"/.gradle/jdks/*/ 2>/dev/null | sort -V) ; do
    if [ -x "$candidate/bin/javac" ]; then JAVA_HOME="$candidate"; break; fi
  done
fi
[ -x "${JAVA_HOME:-}/bin/javac" ] || { echo "no JDK with javac found; set JAVA_HOME" >&2; exit 1; }
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

export TMPDIR="${ZEDCORE_TMPDIR:-$HOME/.cache/zedcore-build-tmp}"
export GOTMPDIR="$TMPDIR"
mkdir -p "$TMPDIR"

command -v gomobile >/dev/null || {
  echo "gomobile not on PATH. Install it with:" >&2
  echo "  go install golang.org/x/mobile/cmd/gomobile@latest && gomobile init" >&2
  exit 1
}

echo ">>> ndk=$ANDROID_NDK_HOME"
echo ">>> jdk=$JAVA_HOME"

export CGO_LDFLAGS="-Wl,-z,max-page-size=16384,-z,common-page-size=16384"
LDFLAGS="-checklinkname=0 -s -w -X runtime.godebugDefault=multipathtcp=0,tlssha1=1 -extldflags=-Wl,-z,max-page-size=16384,-z,common-page-size=16384"

SINGBOX_VERSION="$(cd "$ROOT/vendor/AndroidLibXrayLite" && go list -m -f '{{.Version}}' github.com/sagernet/sing-box | sed 's/^v//')"
LDFLAGS="$LDFLAGS -X github.com/sagernet/sing-box/constant.Version=$SINGBOX_VERSION"

SINGBOX_TAGS="$(paste -sd, "$ROOT/tools/singbox-tags.txt")"
TARGETS="${TARGETS:-android/arm64,android/arm,android/386,android/amd64}"

RAW="$ROOT/app/libs/zedcore-raw.aar"
OUT="$ROOT/app/libs/zedcore.aar"
mkdir -p "$ROOT/app/libs"

cd "$ROOT/vendor/AndroidLibXrayLite"
# Psiphon was removed; clear both its local replacements and require entries so Go will not look for reference/psiphon-tunnel-core or a missing go.sum entry.
go mod edit \
  -dropreplace=github.com/Psiphon-Labs/psiphon-tunnel-core \
  -droprequire=github.com/Psiphon-Labs/psiphon-tunnel-core \
  -dropreplace=github.com/pion/dtls/v2 \
  -droprequire=github.com/pion/dtls/v2

first_arch="${TARGETS%%,*}"
first_arch="${first_arch#android/}"
GOOS=android GOARCH="$first_arch" go list -m -tags="${SINGBOX_TAGS},android" all >/dev/null

echo ">>> gomobile bind (Xray + sing-box + DNSTT + VayDNS + MasterDNS) with $(go version)"
gomobile bind -v -x -trimpath -androidapi "$ANDROID_API" -target="$TARGETS" -tags="$SINGBOX_TAGS" -ldflags="$LDFLAGS" -o "$RAW" \
  github.com/2dust/AndroidLibXrayLite \
  github.com/sagernet/sing-box/experimental/libbox \
  zeddns \
  masterdnsvpn-go/mobile

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
unzip -o "$RAW" -d "$WORK/aar" >/dev/null

cat > "$WORK/aar/AndroidManifest.xml" <<'EOF'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.cluvex.zedcore">
    <uses-sdk android:minSdkVersion="24" />
</manifest>
EOF
rm -rf "$WORK/aar/res/xml" 2>/dev/null || true

printf -- '-keep class libv2ray.** { *; }\n-keep class libbox.** { *; }\n-keep class zeddns.** { *; }\n-keep class masterdns.** { *; }\n-keep class go.** { *; }\n' >> "$WORK/aar/proguard.txt"

rm -f "$OUT.tmp"
( cd "$WORK/aar" && zip -r "$OUT.tmp" ./ >/dev/null )
mv -f "$OUT.tmp" "$OUT"
rm -f "$RAW"
echo ">>> wrote $OUT"
ls -la "$OUT"
