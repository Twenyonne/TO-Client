# TO Client build instructions

This file is the build procedure for the TO Client source package. The package contains the current TO Client source, including the live-speed, Quick Ping, subscription Ping Test, launch, engines, share, and subscription fixes described in CHANGES.txt. It does not contain a new native-build workflow. Follow the existing ZedSecure 3.1.3 fetch and build steps below. Follow them in order. Do not treat a missing `zedcore.aar` or a missing engine `.so` as a deleted project file. Those binaries are generated or downloaded before Gradle runs, using the scripts and workflows already in this tree.

## A. What this project is

TO Client is one Android application.

| Item | Value | Where it is set |
| --- | --- | --- |
| Project name | TO Client | `settings.gradle.kts` (`rootProject.name = "TOClient"`), application label in `app/src/main/AndroidManifest.xml` |
| Application id | `com.toclient.android` | `app/build.gradle.kts` (`-PtoClientOriginal=true`) |
| App version | `2.0.0`, versionCode `9` | `app/build.gradle.kts` |
| Namespace | `dev.cluvex.zedsecure` | `app/build.gradle.kts` |
| Launcher | `com.toclient.android.MainActivity` | `app/src/main/AndroidManifest.xml` |
| minSdk | 24 | `app/build.gradle.kts` |
| targetSdk | 36 | `app/build.gradle.kts` |
| compileSdk | 37 (`release(37)`) | `app/build.gradle.kts` |
| Functional core | ZedSecure 3.1.3, versionCode 32 | `gradle.properties` (`zedsecure.versionName`, `zedsecure.versionCode`) |
| UI | TO Client screens, Orb, glass surfaces, themes | `:ui` module |
| License | AGPL-3.0 | `LICENSE`, `COPYRIGHT`, `NOTICE` |

The visual identity is TO Client. Connection, profiles, subscriptions, engines, and the VPN service come from the ZedSecure 3.1.3 integration. They are not simulated.

Gradle ABI splits in `app/build.gradle.kts` request `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`, with a universal APK disabled. The native fetch/build workflow in `.github/workflows/android-natives.yml`, and `tools/build-tor-android.sh`, produce libraries for `arm64-v8a`, `armeabi-v7a`, and `x86_64` only. The three committed OpenConnect libraries cover those same three ABIs. There is no committed 32-bit x86 OpenConnect library, and the natives workflow does not build x86 engine libraries. `tools/build-zedcore.sh` currently requests gomobile targets `android/arm64,android/arm,android/386,android/amd64`.

Major native components:

- `zedcore.aar`, generated, contains `libgojni.so`. That library is the gomobile binding for Xray, sing-box, Psiphon, DNSTT, VayDNS, and MasterDNS. `tools/build-zedcore.sh` binds `github.com/2dust/AndroidLibXrayLite`, `github.com/sagernet/sing-box/experimental/libbox`, `github.com/Psiphon-Labs/psiphon-tunnel-core/MobileLibrary/psi`, `zeddns`, and `masterdnsvpn-go/mobile`.
- Tor, obfs4, Snowflake, Conjure, SNI spoof, HevTun, and Zeptun are separate `.so` files placed in `app/src/main/jniLibs/<abi>/`.
- OpenConnect is the only engine `.so` stored in this source package.
- IKEv2 uses Android's built-in IPsec client. SSH uses the `jsch` dependency. Neither adds a project `.so`.

## B. Why the large native binaries are not in this ZIP

This package follows the ZedSecure source-repository model. ZedSecure 3.1.3's published source archive is about 16.6 MB and does not contain `zedcore.aar` or the generated engine `.so` files. This package uses the same rule.

Their absence is intentional.

- `app/libs/zedcore.aar` is a build output of `tools/build-zedcore.sh`. `.gitignore` ignores `*.aar` and `/app/libs/*.aar`.
- `libgojni.so` is not a separate source file. `gomobile bind` puts it inside `zedcore.aar` at `jni/<abi>/libgojni.so`. Gradle extracts it from that AAR while packaging the APK.
- `libtor.so`, `libobfs4proxy.so`, `libsnowflake.so`, `libconjure.so`, `libsnispoof.so`, `libhev-socks5-tunnel.so`, `libzeptun.so`, and `libzeptun-jni.so` are downloaded or compiled by `.github/workflows/android-natives.yml`. `.gitignore` ignores `*.so` and `/app/src/main/jniLibs/`, then un-ignores only `libopenconnect.so`.
- `local.properties`, `.kotlin/`, `build/`, and `.gradle/` are machine or generated state. They are not source.

`app/build.gradle.kts` still contains `implementation(files("libs/zedcore.aar"))`. The AAR must exist on disk before `:app:assembleDebug` compiles. Create it with the steps below. Do not add a placeholder AAR.

## C. Prerequisites

Versions below are the ones this project and its workflows name. They are not suggestions.

| Requirement | What this project expects | Source |
| --- | --- | --- |
| JDK | Temurin 21 in CI. `app/build.gradle.kts` compiles Java and Kotlin for JVM 17. `tools/build-zedcore.sh` searches for a JDK 21 `javac`, then JDK 17. The Psiphon class injection inside that script compiles with `javac -source 1.8 -target 1.8`. | `.github/workflows/android-release.yml`, `app/build.gradle.kts`, `tools/build-zedcore.sh` |
| Gradle | 9.7.1, from the wrapper | `gradle/wrapper/gradle-wrapper.properties` |
| Android Gradle Plugin | 9.3.2 | `gradle/libs.versions.toml` |
| Kotlin | 2.2.10 | `gradle/libs.versions.toml` |
| Android SDK command-line tools | `$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager` | `.github/workflows/android-release.yml` |
| Android SDK platform | Platform 37, because `compileSdk { version = release(37) }` | `app/build.gradle.kts` |
| Android SDK platform used by the core script | The newest `platforms/*/android.jar` under `ANDROID_HOME`. Install platform 37 so that newest jar is the one the app compiles against. | `tools/build-zedcore.sh` |
| Build-tools | Not pinned. The release workflow takes the newest directory under `$ANDROID_HOME/build-tools` for `zipalign`, `apksigner`, and `aapt2` after Gradle finishes. | `.github/workflows/android-release.yml` |
| NDK | `ndk;28.2.13676358`. The release workflow refuses an NDK whose version starts with 27 or older, because that linker cannot read the cronet archive. `tools/build-zedcore.sh` uses `ANDROID_NDK_HOME` or the newest NDK under `$ANDROID_HOME/ndk`. | `.github/workflows/android-release.yml`, `tools/build-zedcore.sh` |
| Go, core AAR | 1.26.3. The script sets `GOTOOLCHAIN=go1.26.3`. CI installs Go 1.26.3. | `tools/build-zedcore.sh`, `.github/workflows/android-release.yml` |
| Go, Snowflake | 1.24.13 for this batch; the native workflow starts with Go 1.24 | `.github/workflows/android-natives.yml`, pinned Snowflake `go.mod` |
| Go, SNI spoof | 1.25.6, as required by the pinned `v0.7.2` source; CI permits automatic toolchain switching from its 1.24 launcher | pinned SNI-spoof `go.mod` |
| gomobile and gobind | `go install golang.org/x/mobile/cmd/gomobile@latest` and `go install golang.org/x/mobile/cmd/gobind@latest`, then `gomobile init` | `.github/workflows/android-release.yml`, `tools/build-zedcore.sh` |
| Git | Required. `tools/fetch-cores.sh` runs `git clone` and `git checkout`. | `tools/fetch-cores.sh` |
| GitHub CLI | Required for the Zeptun step as written: `gh release download` | `.github/workflows/android-natives.yml` |
| Python 3 | Used by the Snowflake step to read `go mod download -json` | `.github/workflows/android-natives.yml` |
| Network | Required. Core clones, Go modules, Tor archives, the Zeptun release, the Gradle distribution, and Maven dependencies are not in this ZIP. | scripts and workflows above |
| `binutils` `readelf` | Used by the natives workflow to check Tor, HevTun, and JNI symbols | `.github/workflows/android-natives.yml` |
| `curl`, `tar`, `unzip`, `patch`, `make`, a host C compiler, Perl with its standard modules | Required by `tools/build-tor-android.sh` and the natives workflow | `tools/build-tor-android.sh`, `.github/workflows/android-natives.yml` |

No `local.properties` file is included. Create it after installing the SDK. It is listed in `.gitignore`.

A release signature is not included. `app/build.gradle.kts` signs release builds only when `keystore.properties` exists. Debug builds do not need it.

### Pinned core identity and clean-machine boundary

The reference is **ZedSecure v3.1.3**, official repository `https://github.com/CluvexStudio/ZedSecure`, reference commit **`915508cdce8be4dd9a1d99d039795e81d06d5464`**. `tools/core-sources.txt` contains the exact engine commits used by that reference. Never replace them with branch heads or a newer ZedSecure release.

**Included:** application/shared/UI source, configuration, Gradle wrapper/version catalog, tests, fetch/build scripts, core pins, sing-box tags, Tor patch, three OpenConnect libraries and required assets.

**Intentionally excluded:** `zedcore.aar`, generated native engines, APKs, fetched `vendor/` and `reference/` directories, JDK/SDK/NDK/Go installations, Gradle/Go/build/IDE caches, local SDK paths, temporary intermediates and signing secrets. Every omitted Android native engine has its existing recipe in sections D and E. Absence of the AAR is not a request to upload it: build it from source before Gradle.

For this batch, the tools were Temurin **21.0.12.1+1** and **17.0.20.1+1**, Go **1.26.3**, Android platform **37.0 revision 2**, NDK **28.2.13676358**, build-tools **36.0.0**, and the binding-tool revision in D.4. JDK 17 is needed by the existing shared/desktop JVM toolchain even when the Gradle launcher uses JDK 21. Install standard host utilities from section C, including `zip`, `patch` and Perl's standard modules (on Amazon Linux, `perl-core` supplies them).

Set `JAVA_HOME` to JDK 21 and `JDK17_HOME` to JDK 17; `ANDROID_HOME` to the SDK; `ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"`; and include `$JAVA_HOME/bin`, Go, and `$HOME/go/bin` on PATH. Go module/binding downloads require network access. A typical Linux source build can require substantial temporary disk and memory. Optional `GOMAXPROCS=2` and `GOFLAGS=-p=2` limit concurrency without changing build tags or engine flags. `ZEDCORE_TMPDIR` can point outside the project.

This batch uses the existing `TARGETS=android/arm64` override: its AAR contains ARM64 JNI only. The unchanged core script defaults to `android/arm64,android/arm,android/386,android/amd64`. Its `TARGETS` environment override is supported by the existing script. The official reference defaults to three ABIs, without 386; TO Client adds the x86 binding target without changing core sources. The other native workflow covers only ARM64, ARM32 and x86_64; no complete x86 engine set is provided. For an ARM64-only native preparation, use the same versions/flags in D.5, `ABIS=arm64-v8a` for the Tor script, `APP_ABI=arm64-v8a` for Hev, and the ARM64 iteration in the Go/expert-bundle steps. Copy Zeptun's `jniLibs/arm64-v8a/` and preserve the included ARM64 OpenConnect library. Do not claim that the other generated splits have engines that were not prepared.

The Zeptun step may use the exact public asset URL `https://github.com/Noisemux/zeptun/releases/download/v1.1.1/zeptun-android-jniLibs.zip` with `curl -fL` instead of GitHub CLI authentication. This acquires the same pinned release asset, not a CI artifact or a different engine.

After preparation, with both JDKs installed, the existing Gradle tasks can be run as follows (no project configuration changes):

```sh
./gradlew --no-daemon --max-workers=1 \
  -Dorg.gradle.jvmargs="-Xmx1536m -XX:MaxMetaspaceSize=640m -Dfile.encoding=UTF-8" \
  -Pkotlin.compiler.execution.strategy=in-process \
  -Porg.gradle.java.installations.paths="$JDK17_HOME,$JAVA_HOME" \
  :app:testDebugUnitTest :shared:desktopTest :app:assembleDebug
```

The delivered ARM64 APK is `app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`. Debug signing uses the unchanged Android debug signing configuration; release signing requires separately held keys and is not needed for this debug command. A clean machine generates its own debug key. Rebuilding source alone cannot reproduce a previous APK's signing certificate: installing as an update while retaining that identity requires the original debug keystore, held securely outside the Source ZIP. Check certificates with `apksigner verify --print-certs` before distributing an update; never treat a successful build as proof that its certificate matches an earlier APK.

## D. Clean-build workflow

Run these steps from the unpacked `TO-Client` directory. The commands are the project's own scripts, or the shell already stored in `.github/workflows/android-natives.yml` and `.github/workflows/android-release.yml`. CI path variables are replaced with local paths. The logic is not rewritten.

### 1. Unpack

```sh
unzip TO-Client-1.5.0-Source.zip
cd TO-Client
chmod +x gradlew tools/fetch-cores.sh tools/build-zedcore.sh tools/build-tor-android.sh
```

### 2. Configure the Android SDK and JDK

```sh
export JAVA_HOME=/path/to/temurin-21
export ANDROID_HOME="$HOME/Android/Sdk"
export PATH="$JAVA_HOME/bin:$HOME/go/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
yes | sdkmanager --licenses
sdkmanager --install "platforms;android-37.0" "ndk;28.2.13676358"
printf 'sdk.dir=%s\n' "$ANDROID_HOME" > local.properties
```

`sdkmanager --install "ndk;28.2.13676358"` is the install line from `.github/workflows/android-release.yml`. Platform 37 is required by `compileSdk { version = release(37) }`.

### 3. Fetch the pinned core sources

Pinned URLs and commits are `tools/core-sources.txt`. `tools/fetch-cores.sh` clones each one. It uses `GIT_TOKEN` when that variable is set.

`.github/workflows/android-release.yml` removes the OpenConnect source line before fetching, because the OpenConnect `.so` files are already in the package and that clone can be private:

```sh
./tools/fetch-cores.sh vendor/AndroidLibXrayLite vendor/xray-core vendor/qpack-patched \
  reference/psiphon-tunnel-core reference/sing-openvpn reference/MasterDnsVPN \
  reference/vaydns reference/amneziawg-go
```

The CI job filters the OpenConnect line before calling the same fetch script. Locally, the existing script accepts explicit path arguments, so the command above selects exactly the same eight core repositories without editing the pin file. Do not delete `app/src/main/jniLibs/*/libopenconnect.so`.

If a CluvexStudio clone asks for credentials, export `GIT_TOKEN` and run `./tools/fetch-cores.sh` again. The script rewrites `https://` remotes with that token.

### 4. Build `app/libs/zedcore.aar`

```sh
export GOTOOLCHAIN=go1.26.3
go install golang.org/x/mobile/cmd/gomobile@v0.0.0-20260908204917-8b95e45f8d3e
go install golang.org/x/mobile/cmd/gobind@v0.0.0-20260908204917-8b95e45f8d3e
export PATH="$HOME/go/bin:$PATH"
gomobile init
TARGETS=android/arm64 ./tools/build-zedcore.sh
test -f app/libs/zedcore.aar
```

The workflow installs the two tools with `@latest`; the explicit `v0.0.0-20260908204917-8b95e45f8d3e` above records the exact revision resolved for this batch, preventing tool drift in another build. It does not change core engine/module pins. `gomobile init` is the existing install hint. The script writes `app/libs/zedcore.aar` and deletes its temporary `zedcore-raw.aar`. Do not run `go mod tidy` on the fetched AndroidLibXrayLite module: its independent binding roots must remain declared.

### 5. Obtain the other Android native libraries

Run this from the project root. It is `.github/workflows/android-natives.yml` with `GITHUB_WORKSPACE` set to the project directory and `RUNNER_TEMP` set to a local temp directory. Versions are the workflow `env` block. `tools/build-tor-android.sh` keeps its own defaults: Tor `0.4.9.13`, OpenSSL `3.6.5`, libevent `2.1.12-stable`, API 24, ABIs `arm64-v8a armeabi-v7a x86_64`. The workflow does not override `TOR_VERSION`. `TOR_BUNDLE=14.5.1` is only the Tor Expert Bundle used for obfs4 and Conjure.

```sh
set -euo pipefail
cd "$(pwd)"
export GITHUB_WORKSPACE="$(pwd)"
export RUNNER_TEMP="${RUNNER_TEMP:-$HOME/.cache/toclient-natives}"
mkdir -p "$RUNNER_TEMP"
export TOR_BUNDLE=14.5.1
export SNOWFLAKE_VERSION=v2.14.1
export SNISPOOF_VERSION=v0.7.2
export HEV_RELEASE=2.18.0
export ZEPTUN_RELEASE=v1.1.1
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"

# Tor, from tools/build-tor-android.sh, then obfs4 and Conjure from the expert bundle.
NDK=$(ls -d "$ANDROID_HOME"/ndk/* | sort -V | tail -1)
NDK="$NDK" OUT="$PWD/out" WORK="$RUNNER_TEMP/tor-build" ./tools/build-tor-android.sh
for abi in arm64-v8a armeabi-v7a x86_64; do
  so="out/$abi/libtor.so"
  grep -aq -- '--fake-hosts' "$so"
done
for pair in "aarch64 arm64-v8a" "armv7 armeabi-v7a" "x86_64 x86_64"; do
  set -- $pair
  url="https://archive.torproject.org/tor-package-archive/torbrowser/${TOR_BUNDLE}/tor-expert-bundle-android-$1-${TOR_BUNDLE}.tar.gz"
  rm -rf teb && mkdir teb && curl -fsSL "$url" | tar -xz -C teb
  mkdir -p "out/$2"
  cp teb/tor/pluggable_transports/lyrebird "out/$2/libobfs4proxy.so"
  if [ -f teb/tor/pluggable_transports/conjure-client ]; then
    cp teb/tor/pluggable_transports/conjure-client "out/$2/libconjure.so"
  else
    echo "warning: no conjure-client for $2"
  fi
done

# Snowflake uses the native job's Go 1.24 toolchain. The pinned SNI source
# itself requires Go 1.25.6; select it only for that build below.
export GOTOOLCHAIN=go1.24.13
NDK="$ANDROID_HOME/ndk/$(ls -1 "$ANDROID_HOME/ndk" | sort -V | tail -1)"
SNOWFLAKE=$(go mod download -json "gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/snowflake/v2@$SNOWFLAKE_VERSION" \
  | python3 -c 'import sys, json; print(json.load(sys.stdin)["Dir"])')
test -d "$SNOWFLAKE/client"
git clone -q --depth 1 -b "$SNISPOOF_VERSION" https://github.com/aleskxyz/SNI-Spoofing-Go.git snispoof
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
for triple in "arm64:arm64-v8a:aarch64-linux-android24-clang" \
              "arm:armeabi-v7a:armv7a-linux-androideabi24-clang" \
              "amd64:x86_64:x86_64-linux-android24-clang"; do
  arch=${triple%%:*}; rest=${triple#*:}; abi=${rest%%:*}; cc=${rest#*:}
  mkdir -p "out/$abi"
  export CGO_ENABLED=1 CC="$BIN/$cc" GOOS=android GOARCH=$arch GOARM=7
  ( cd "$SNOWFLAKE" && go build -trimpath -ldflags="-s -w -checklinkname=0" -o "$GITHUB_WORKSPACE/out/$abi/libsnowflake.so" ./client )
  ( cd snispoof && GOTOOLCHAIN=go1.25.6 go build -trimpath -ldflags="-s -w" -o "$GITHUB_WORKSPACE/out/$abi/libsnispoof.so" . )
done

# HevTun.
git clone -q --depth 1 --branch "$HEV_RELEASE" --recursive https://github.com/heiher/hev-socks5-tunnel hev/jni
NDK=$(ls -d "$ANDROID_HOME"/ndk/* | sort -V | tail -1)
"$NDK/ndk-build" -C hev -j"$(nproc)" APP_ABI="arm64-v8a armeabi-v7a x86_64" APP_MODULES=hev-socks5-tunnel
for abi in arm64-v8a armeabi-v7a x86_64; do
  mkdir -p "out/$abi"
  cp "hev/libs/$abi/libhev-socks5-tunnel.so" "out/$abi/"
done

# Zeptun. Requires GitHub CLI auth in GH_TOKEN, as the workflow sets GH_TOKEN.
mkdir -p out
gh release download "$ZEPTUN_RELEASE" --repo Noisemux/zeptun \
  --pattern 'zeptun-android-jniLibs.zip' --output zeptun.zip --clobber
unzip -q -o zeptun.zip -d zep
cp -r zep/jniLibs/* out/
find out -type f -exec chmod +x {} +
```

On GitHub, those four blocks are separate jobs and their `out/` trees are uploaded as `native-tor`, `native-go`, `native-hev`, and `native-prebuilt`. Locally they can share one `out/` directory because each block writes different file names, except that every block creates `out/<abi>/`. Copying each result into the same `out/<abi>/` matches the later merge.

If the Tor Expert Bundle has no `conjure-client` for an ABI, the workflow prints a warning and continues. That is existing behavior, not a failed source package. The x86_64 bundle has historically omitted it.

### 6. Copy generated artifacts where Gradle expects them

`app/libs/zedcore.aar` is already in place after step 4. `.github/workflows/android-release.yml` then does:

```sh
mkdir -p app/libs app/src/main/jniLibs
cp artifacts/zedcore/zedcore.aar app/libs/
for a in artifacts/native-*/; do cp -r "$a"* app/src/main/jniLibs/ 2>/dev/null || true; done
```

Local equivalent, after step 5 wrote `out/<abi>/`:

```sh
mkdir -p app/libs app/src/main/jniLibs
test -f app/libs/zedcore.aar
for abi in arm64-v8a armeabi-v7a x86_64; do
  mkdir -p "app/src/main/jniLibs/$abi"
  cp -a "out/$abi/." "app/src/main/jniLibs/$abi/"
done
```

Copy into the existing `jniLibs` directories. Do not replace those directories. The committed `libopenconnect.so` files must remain.

Before Gradle, these files must exist for each of `arm64-v8a`, `armeabi-v7a`, and `x86_64`, except where the workflow itself only warns:

- `app/libs/zedcore.aar`
- `app/src/main/jniLibs/<abi>/libtor.so`
- `app/src/main/jniLibs/<abi>/libobfs4proxy.so`
- `app/src/main/jniLibs/<abi>/libsnowflake.so`
- `app/src/main/jniLibs/<abi>/libsnispoof.so`
- `app/src/main/jniLibs/<abi>/libhev-socks5-tunnel.so`
- `app/src/main/jniLibs/<abi>/libzeptun.so`
- `app/src/main/jniLibs/<abi>/libzeptun-jni.so`
- `app/src/main/jniLibs/<abi>/libopenconnect.so` (already in the source package)
- `app/src/main/jniLibs/<abi>/libconjure.so` when the expert bundle contained `conjure-client`

`libgojni.so` is inside the AAR. Do not also copy it into `jniLibs`.

### 7. Run Gradle

Debug APK, which does not need a release keystore:

```sh
./gradlew :app:assembleDebug
```

The release workflow runs:

```sh
./gradlew --no-daemon :app:testDebugUnitTest :app:assembleRelease
```

The first Gradle run downloads Gradle 9.7.1 and the Maven dependencies named in `gradle/libs.versions.toml`. Network is required.

### 8. Locate the APK

ABI splits are enabled and `isUniversalApk = false`, so Gradle writes one APK per requested ABI:

```text
app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk
app/build/outputs/apk/debug/app-x86_64-debug.apk
app/build/outputs/apk/debug/app-x86-debug.apk
```

The x86 APK is requested by `app/build.gradle.kts`. The natives workflow does not supply x86 engine libraries, and this package has no x86 `libopenconnect.so`. Use `app-arm64-v8a-debug.apk` for a normal device. `arm64-v8a` is the ABI the ZedSecure README names for almost every phone.

A release build, after the release Gradle command, is:

```text
app/build/outputs/apk/release/app-<abi>-release.apk
```

That is the path `.github/workflows/android-release.yml` checks.

### 9. Verify the APK

The release workflow checks the package with `aapt2 dump badging` and `apksigner verify`. For the debug APK:

```sh
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
APK=app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
"$BT/aapt2" dump badging "$APK" | head
unzip -l "$APK" | grep 'lib/arm64-v8a/'
```

`aapt2 dump badging` should show `package: name='com.toclient.android'`, `versionCode='2'`, and `versionName='1.5.0'`. The library list should include `libgojni.so` and the arm64 engine libraries that were copied before Gradle. `libgojni.so` comes from the AAR, not from `jniLibs`.

### 10. Verify core identity, bindings and intentionally excluded outputs

Verify fetched sources before accepting a newly generated AAR:

```sh
while read -r path url revision; do
  case "$path" in ''|\#*|reference/openconnect) continue ;; esac
  test "$(git -C "$path" rev-parse HEAD)" = "$revision" || exit 1
done < tools/core-sources.txt
go version
go version -m "$(command -v gomobile)"
go version -m "$(command -v gobind)"
unzip -t app/libs/zedcore.aar
unzip -l app/libs/zedcore.aar | grep 'jni/arm64-v8a/libgojni.so'
WORK=$(mktemp -d)
unzip -p app/libs/zedcore.aar classes.jar > "$WORK/classes.jar"
jar tf "$WORK/classes.jar" | grep -E 'libv2ray/(Libv2ray|CoreController|CoreCallbackHandler)\.class|libbox/(Libbox|BridgeSession)\.class|ca/psiphon/PsiphonTunnel\.class'
rm -rf "$WORK"
sha256sum app/libs/zedcore.aar
APK=app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
BT="$ANDROID_HOME/build-tools/36.0.0"
"$BT/apksigner" verify "$APK"
"$BT/aapt2" dump badging "$APK" | head
unzip -l "$APK" | grep 'lib/arm64-v8a/'
sha256sum "$APK"
```

For the ARM64 source build in this batch, `zedcore.aar` was **44,969,889 bytes**, SHA-256 **`748b214211f1a77be8ba1d45a059c76d965108a0e068691acf8cbec0b7674580`**. It contained real `go`, `libv2ray`, `libbox`, `psi`, `ca.psiphon`, `zeddns` and `masterdns` bindings, with one `jni/arm64-v8a/libgojni.so`; the native ELF machine was AArch64 and load alignment was `0x4000`. This checksum identifies this generated archive, not the official multi-ABI CI ZIP. ZIP timestamps and host/build paths can affect independently generated checksums; source commit/toolchain/ABI and binding checks remain required rather than assuming a version label proves identity.

The ARM64 APK must contain `libgojni.so` from the AAR and all nine libraries prepared/included in D.6 (including Conjure when present in the bundle). Run native/ZIP integrity checks before treating an assembled APK as an engine-complete artifact. The app identity remains `com.toclient.android`, version `1.5.0` / code `2`; the underlying reference is independently pinned to ZedSecure `3.1.3` / code `32`.

When packaging a Source ZIP, include source/configuration/tests/scripts/pins/assets and the three intentionally included OpenConnect libraries. Exclude `app/libs/*.aar`, all other generated `.so` files, APKs, fetched repositories, `out/`, `build/`, `.gradle/`, `.kotlin/`, IDE/cache/temp directories, and local/signing properties. Record the delivered APK and ZIP sizes/checksums in the accompanying `CHANGES.txt`. The archive must retain this document, `tools/core-sources.txt`, `tools/fetch-cores.sh`, `tools/build-zedcore.sh`, `tools/singbox-tags.txt`, `tools/build-tor-android.sh`, `tools/tor-fake-sni.patch`, native workflows, wrapper/version catalog and tests.

## E. Generated files

| Generated file | Generated or downloaded by | Source or dependency | Destination Gradle reads | Why it is needed |
| --- | --- | --- | --- | --- |
| `zedcore.aar` | `tools/build-zedcore.sh` after `tools/fetch-cores.sh` | Pinned repos in `tools/core-sources.txt`; gomobile bind of AndroidLibXrayLite, sing-box libbox, Psiphon, zeddns, MasterDNS | `app/libs/zedcore.aar`, via `implementation(files("libs/zedcore.aar"))` | Compiles and packages the Xray, sing-box, Psiphon, DNSTT, VayDNS, and MasterDNS core |
| `libgojni.so` | Inside `zedcore.aar` during `gomobile bind`. Not a separate build step. | Same bind as the AAR. One copy per gomobile target. | `jni/<abi>/libgojni.so` inside the AAR. Gradle packages it into `lib/<abi>/libgojni.so` in the APK. | JNI entry points for that core |
| `libtor.so` | `tools/build-tor-android.sh`, invoked by `.github/workflows/android-natives.yml` | Tor `0.4.9.13`, OpenSSL `3.6.5`, libevent `2.1.12-stable`, patch `tools/tor-fake-sni.patch` | `app/src/main/jniLibs/<abi>/libtor.so` | Tor engine, including the fake-SNI patch |
| `libobfs4proxy.so` | Copy in `.github/workflows/android-natives.yml` | Tor Expert Bundle `14.5.1`, file `tor/pluggable_transports/lyrebird` | `app/src/main/jniLibs/<abi>/libobfs4proxy.so` | obfs4 pluggable transport |
| `libsnowflake.so` | `go build` in `.github/workflows/android-natives.yml` | `gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/snowflake/v2` at `v2.14.1`, Go 1.24 | `app/src/main/jniLibs/<abi>/libsnowflake.so` | Snowflake pluggable transport |
| `libconjure.so` | Copy in `.github/workflows/android-natives.yml`, only if the bundle has `conjure-client` | Tor Expert Bundle `14.5.1`, file `tor/pluggable_transports/conjure-client` | `app/src/main/jniLibs/<abi>/libconjure.so` | Conjure pluggable transport. The workflow warns and continues when an ABI bundle has no client. |
| `libsnispoof.so` | `go build` in `.github/workflows/android-natives.yml` | `https://github.com/aleskxyz/SNI-Spoofing-Go.git` tag `v0.7.2` | `app/src/main/jniLibs/<abi>/libsnispoof.so` | SNI spoof helper |
| `libhev-socks5-tunnel.so` | `ndk-build` in `.github/workflows/android-natives.yml` | `https://github.com/heiher/hev-socks5-tunnel` branch `2.18.0`, module `hev-socks5-tunnel` | `app/src/main/jniLibs/<abi>/libhev-socks5-tunnel.so` | TUN stack used by the tunnel |
| `libzeptun.so` and `libzeptun-jni.so` | `gh release download` in `.github/workflows/android-natives.yml` | `Noisemux/zeptun` release `v1.1.1`, asset `zeptun-android-jniLibs.zip` | `app/src/main/jniLibs/<abi>/` | Zeptun tunnel libraries |

Already in this source package, and not regenerated by the Android release job:

| File | Why it is already present |
| --- | --- |
| `app/src/main/jniLibs/arm64-v8a/libopenconnect.so` | Committed OpenConnect library. `.gitignore` un-ignores `libopenconnect.so`. |
| `app/src/main/jniLibs/armeabi-v7a/libopenconnect.so` | Same. The release workflow does not build this ABI. |
| `app/src/main/jniLibs/x86_64/libopenconnect.so` | Same. |
| `app/src/main/assets/tor/geoip` and `geoip6` | Tor GeoIP assets stored with the source. |
| Fonts, flags, and other `res/` and `composeResources/` files | App assets, not native build outputs. |
| `gradle/wrapper/gradle-wrapper.jar` | Gradle wrapper. |
| `tools/fetch-cores.sh`, `tools/build-zedcore.sh`, `tools/build-tor-android.sh`, `tools/core-sources.txt`, `tools/tor-fake-sni.patch`, `tools/singbox-tags.txt` | The reproduction scripts and pins. |
| `.github/workflows/android-natives.yml`, `android-release.yml`, `openconnect-native.yml`, `release.yml`, `desktop-natives.yml`, `desktop-release.yml` | The CI form of the same workflow. |

`.github/workflows/openconnect-native.yml` can rebuild arm64 and x86_64 OpenConnect from `reference/openconnect`. It is not part of `android-release.yml`. A normal build uses the three committed libraries. armeabi-v7a OpenConnect is not produced by that workflow.

Desktop workflows are in the tree. They are not required to build the Android APK.

## F. Troubleshooting

**missing JDK or javac.** `tools/build-zedcore.sh` exits with `no JDK with javac found; set JAVA_HOME` unless it finds JDK 21 or JDK 17. Install Temurin 21, export `JAVA_HOME`, and put `$JAVA_HOME/bin` on `PATH`. `javac` must be executable. Gradle also needs that JDK. Java 17 satisfies the `app/build.gradle.kts` target. The CI file uses 21.

**missing Android SDK.** `tools/build-zedcore.sh` defaults `ANDROID_HOME` to `$HOME/Android/Sdk` and exits with `no android.jar under $ANDROID_HOME/platforms` when no platform is installed. Install command-line tools and platform 37, then write `sdk.dir=` into `local.properties`.

**missing Go.** `./tools/build-zedcore.sh` sets `GOTOOLCHAIN=go1.26.3`. Install Go 1.26.3, or a Go that can download that toolchain, and export `PATH="$HOME/go/bin:$PATH"`. The native workflow starts with Go 1.24; this batch uses 1.24.13 for Snowflake. Pinned SNI-spoof `v0.7.2` declares Go 1.25.6, so use the per-command override in D.5 instead of forcing it to 1.24. Core builds remain on 1.26.3.

**missing gomobile.** The script exits with `gomobile not on PATH` and prints `go install golang.org/x/mobile/cmd/gomobile@latest && gomobile init`. Run that, and also install `gobind` as `android-release.yml` does, before `./tools/build-zedcore.sh`.

**missing NDK.** The script exits with `no NDK under $ANDROID_HOME/ndk`. Install `ndk;28.2.13676358`. Do not point `ANDROID_NDK_HOME` at NDK 27 or older. The release workflow rejects those versions because the linker cannot read the cronet archive. `tools/build-tor-android.sh` instead requires the variable name `NDK`. The natives workflow sets it.

**native dependency fetch failure.** `tools/fetch-cores.sh` stops on the first failed clone. Read the printed `path <- url @ rev` line and compare it with `tools/core-sources.txt`. For a private GitHub repo, set `GIT_TOKEN` and rerun. OpenConnect source is optional for the Android APK because its `.so` files are already present. The release workflow deletes that one line before fetch. A failed Tor Expert Bundle or Zeptun download is network or release-asset failure. Rerun the exact URL or `gh release download` from section D.5. Do not replace those pins with newer tags.

**generated AAR missing.** Gradle cannot resolve `implementation(files("libs/zedcore.aar"))`. Run sections D.3 and D.4. Confirm `app/libs/zedcore.aar` exists. An empty `app/libs/` directory in the source ZIP is expected.

**generated `.so` missing.** The app can compile once the AAR exists, but the APK will not contain that engine. The release workflow prints `that protocol will not work` for a missing `libtor`, `libobfs4proxy`, `libsnowflake`, `libconjure`, `libsnispoof`, `libhev-socks5-tunnel`, `libopenconnect`, or `libzeptun-jni`. Rerun section D.5 and copy into `app/src/main/jniLibs/<abi>/` without deleting `libopenconnect.so`. A missing `libconjure.so` on an ABI whose expert bundle has no `conjure-client` matches the workflow warning.

**Gradle cannot find a required native dependency.** If the error names `libs/zedcore.aar`, the AAR was not built. If packaging later lacks `lib/<abi>/*.so`, the copy in section D.6 did not land in `app/src/main/jniLibs`. Gradle does not look in `out/` or in `build/tor-android`.

**ABI mismatch.** Device APK: `app-arm64-v8a-debug.apk`. Older 32-bit ARM: `app-armeabi-v7a-debug.apk`. An x86_64 emulator image needs `app-x86_64-debug.apk`. The x86 split has no engine libraries from the current natives workflow. `libgojni.so` ABI comes from the AAR targets in `tools/build-zedcore.sh`, not from `jniLibs`.

**offline or no network.** This source package cannot build the core offline. `fetch-cores.sh`, `build-zedcore.sh`, `build-tor-android.sh`, the expert-bundle downloads, Snowflake, SNI spoof, HevTun, Zeptun, Gradle 9.7.1, and Maven all need network. The only engine binaries present offline are the three `libopenconnect.so` files, and they are not enough to compile the app without `zedcore.aar`.

## What not to change to make the source package smaller

Do not delete Kotlin, Java, resources, `tools/`, workflows, assets, fonts, flags, GeoIP files, or the three OpenConnect libraries. Do not commit `zedcore.aar` or the generated `.so` files back into a source archive. Generate them with the steps above.
