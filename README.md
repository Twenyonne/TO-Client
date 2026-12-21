<div align="center">

# TO Client

**Glassmorphic Android VPN Client · Bypass & Gaming Dual Mode · Live 3D Journey**

**English** · [فارسی (Persian)](README.fa.md) · [Privacy Policy](PRIVACY.md) · [License (AGPL-3.0)](LICENSE) · [Support Development](https://doneat.pages.dev)

<br/>

<img src="docs/screenshots/hero-showcase.jpg" alt="TO Client — Gaming HUD, Home Orb, and 3D Connection Journey" width="100%" />

</div>

<br/>

**TO Client v2.0.0** combines a custom glassmorphic Android interface, dedicated **Bypass** and **Gaming** workflows, a live 3D Connection Journey globe, real-time speed & ping diagnostics, and encrypted backup portability—powered by the open-source multi-engine networking core derived from [ZedSecure](https://github.com/CluvexStudio/ZedSecure).

> Developed by **@errf** · Special thanks to **Seeyen** · [Support Development](https://doneat.pages.dev)

---

## Visual Tour

<div align="center">

<img src="docs/screenshots/showcase-themes.jpg" alt="Light Mode & 10 Accent Themes" width="100%" />

*Light Mode & 10 Accent Palettes (Including Hello Kitty)*

<br/>

<img src="docs/screenshots/showcase-tools.jpg" alt="Built-in Speed Test & Profiles Management" width="100%" />

*Built-in HTTP Speed Test (`TO / PULSE`) & Subscription / Profile Management*

</div>

---

## Key Features

- **Dual Mode Architecture (Bypass & Gaming):**
  - Independent **Bypass** and **Gaming** saved profiles, dedicated Gaming HUD (`UDP LINK LOCKED`), per-app / per-game split tunneling, MTU tuning, and separate Android **Quick Settings** tiles (`TO Client` & `TO Gaming`).
  - Synchronized disconnect/reconnect state across Home, Gaming HUD, notification controls, and Quick Settings tiles.
- **Interactive 3D Connection Journey:**
  - Live globe visualization showing your device-to-exit path, proportional country framing, and multi-territory outlines & flags when connected.
- **Multi-Engine Core (via ZedSecure Integration):**
  - Xray (`VLESS`, `VMess`, `Trojan`, `Shadowsocks`, `Reality`, `XHTTP`, `SplitHTTP`), `sing-box`, `WireGuard` / `AmneziaWG`, `Psiphon`, `Tor / obfs4 / Snowflake / Conjure`, DNS tunnels (`MasterDNS`, `VayDNS / dnstt`), `SSH`, `IKEv2`, and `OpenConnect`.
- **Subscriptions, Search & Latency Testing:**
  - Remaining quota & expiry tracking, auto-select / auto-update intervals, quick ping, batch TCP/URL ping testing, and instant search & latency sorting.
- **Built-in Speed Test & Diagnostics:**
  - Measured throughput & jitter gauge (`TO / PULSE`), live session speed sparkline, public exit IP & ISP lookup, and full core log viewer.
- **Bilingual RTL/LTR UI & 10 Themes:**
  - Native English and Persian support, Dark & Light modes, and 10 accent themes (`Default`, `Ocean Blue`, `Electric Purple`, `Emerald`, `Cyan / Aqua`, `Amber`, `Rose`, `Crimson`, `Gray`, `Hello Kitty`).
- **Encrypted Storage & Portable Backups:**
  - Keystore-backed local vault, `TOCLIENT-BACKUP` encrypted portable backup files, and `.zsx` profile export.
- **Privacy First:**
  - Zero accounts, zero telemetry, zero ads. Optional GitHub Releases update check in **Settings → About** (disabled in Google Play builds).

---

## Distribution Variants

| Variant | Application ID | GitHub Update Checker | Developer Card Action |
| :--- | :--- | :--- | :--- |
| **GitHub / Direct APK** | `com.toclient.android` | Enabled in **Settings → About** | Opens [Support Page](https://doneat.pages.dev) |
| **Google Play Build** (`-PtoClientPlay=true`) | `com.toclient.android` | Disabled (Play Store managed) | Opens GitHub repository |

---

## Build from Source

Generated native binaries (`app/libs/zedcore.aar` and downloaded engine `.so` libraries) are intentionally excluded from git and reproduced via the pinned [ZedSecure](README-ZedSecure.md) build scripts. See [BUILD_INSTRUCTIONS.md](BUILD_INSTRUCTIONS.md) for detailed toolchain setup.

```sh
# 1. Fetch pinned upstream cores
./tools/fetch-cores.sh vendor/AndroidLibXrayLite vendor/xray-core vendor/qpack-patched \
  reference/psiphon-tunnel-core reference/sing-openvpn reference/MasterDnsVPN \
  reference/vaydns reference/amneziawg-go

# 2. Build zedcore.aar (Go 1.26.3, gomobile, Android SDK 37, NDK 28+)
TARGETS=android/arm64 ./tools/build-zedcore.sh

# 3. Build Release APK or Play AAB
./gradlew :app:assembleRelease -PtoClientOriginal=true
./gradlew :app:bundleRelease -PtoClientOriginal=true -PtoClientPlay=true
```

### App Identity

- **Application ID:** `com.toclient.android`
- **Version:** `2.0.0` (`versionCode 9`)
- **Minimum Android:** API 24 (`Android 7.0`)
- **Target / Compile SDK:** `targetSdk 36` / `compileSdk 37`

---

## License & Upstream Attribution

TO Client incorporates functional VPN and core integration work based on **ZedSecure**, Copyright © 2026 **CluvexStudio**, combined with TO Client's original UI architecture, theme system, dual-mode UX, and encrypted backup features.

- Distributed under the **GNU Affero General Public License v3.0** (`GNU AGPL-3.0`) combined with `GPL-3.0` core components.
- Provided **WITHOUT ANY WARRANTY**, without even the implied warranty of merchantability or fitness for a particular purpose.
- Full license texts and third-party notices are preserved in [`LICENSE`](LICENSE), [`COPYRIGHT`](COPYRIGHT), [`NOTICE`](NOTICE), and [`README-ZedSecure.md`](README-ZedSecure.md).

**Credits:**
- Developer: **@errf**
- Special thanks: **Seeyen**
- Upstream core & engines: **CluvexStudio / ZedSecure** and all upstream open-source engine authors listed in [`NOTICE`](NOTICE).
