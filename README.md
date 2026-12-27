<div align="center">
  <img src="docs/assets/glassdeck-banner.png" alt="GlassDeck Banner" width="100%" />

  <p><strong>A sleek, frosted-glass home launcher engineered for Fire OS 7 &amp; Android TV.</strong></p>

  <p>
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-blue.svg?style=flat-square" alt="License: GPLv3" /></a>
    <a href="https://github.com/AizenIndex/glassdeck/releases/tag/v1.0.0"><img src="https://img.shields.io/badge/Release-v1.0.0-00B4D8.svg?style=flat-square" alt="Release: v1.0.0" /></a>
    <img src="https://img.shields.io/badge/Platform-Fire%20OS%207%20%2F%20Android%20TV-2D3748.svg?style=flat-square" alt="Platform: Fire OS 7 / Android TV" />
    <a href="https://buymeacoffee.com/aizenindex"><img src="https://img.shields.io/badge/Buy%20Me%20a%20Coffee-aizenindex-FFDD00.svg?style=flat-square&amp;logo=buy-me-a-coffee&amp;logoColor=000000" alt="Buy Me a Coffee" /></a>
  </p>
</div>

---

**GlassDeck** is a lightweight, fast, and customizable frosted-glass home screen launcher built for unrooted **Amazon Fire TV (Fire OS 7)** and **Android TV (Android 8.0+)** devices. It pairs a calm, ad-free home experience with a built-in Themes & Add-ons Store, parallel APK downloader, internal storage cleaner, 4-button remote remapper, 60fps air mouse cursor, and one-click backup & restore.

## Key Features

- **Frosted Glass UI & Dynamic Theme Engine** — Translucent glass dock, crisp Outfit typography, customizable top-bar styles, and bundled + live GitHub community themes with exact-fit rounded previews.
- **Parallel Background Add-ons & Themes Store** — Up to 3 concurrent downloads with per-item **Pause / Resume** (HTTP `Range` support across redirects), **Cancel**, and persistent APK storage in `Download/GlassDeck/apks/`.
- **Built-in Utility Modules & Widgets** — On-demand Home widgets with zero overhead when disabled: **Weather** (powered by Open-Meteo & GeoNames), **Brightness & Night Dimmer**, **Audio Output**, **Quiet Hours**, **Sleep Timer**, **Photo & Clock Screensavers**, **Ambient App-Glow**, and **RAM Booster**.
- **Internal Storage Cleaner** — Live `StatFs` usage bar, categorized space breakdown, largest-file cleanup, downloaded APK & GlassDeck cache cleaner, and a direct shortcut to Fire OS App Manager.
- **4-Button Remote Remapper + Long-Press Menu (`≡`) 0-Flash Home** — Remap Fire TV remote shortcut buttons to any installed app or action, and use **Long-Press Menu (`≡`)** for instant, zero-flash return to GlassDeck alongside a pre-attached Home cover.
- **60fps Air Mouse Cursor** — Built-in floating pointer for sideloaded non-TV apps with **`2× Play/Pause`** quick toggle, **Long-Press OK**, and **Smart Scroll**.
- **One-Click Backup & Restore** — Save and restore your layout, preferences, dock order, and module configuration to `Download/GlassDeck/glassdeck-backup.json`.
- **Direct GitHub Releases OTA Self-Updater** — Silent 24-hour update check against `AizenIndex/glassdeck` releases with a subtle indicator badge and in-app download & install.

---

## Screenshots

| Home Screen | Store — Themes |
| :---: | :---: |
| ![GlassDeck Home Screen](docs/screenshots/01-home.png) | ![Store Themes Tab](docs/screenshots/02-store-themes.png) |
| **Store — Add-ons** | **Store — Settings** |
| ![Store Add-ons Tab](docs/screenshots/03-store-addons.png) | ![Store Settings Tab](docs/screenshots/04-store-settings.png) |
| **Internal Storage Cleaner** | **Remote & Cursor Settings** |
| ![Internal Storage Cleaner](docs/screenshots/05-storage-cleaner.png) | ![Remote & Cursor Settings](docs/screenshots/06-remote-cursor.png) |

---

## Installation & Fire OS 7 Setup

Download `GlassDeck-v1.0.0.apk` from the [**v1.0.0 Release**](https://github.com/AizenIndex/glassdeck/releases/tag/v1.0.0), connect to your Fire TV over ADB, and run:

```bash
# 1. Install GlassDeck
adb install -r GlassDeck-v1.0.0.apk

# 2. Enable the GlassDeck accessibility service (Home cover, remote remapper & air mouse)
adb shell settings put secure enabled_accessibility_services io.github.aizenindex.glassdeck/com.ivantrj.glasslauncher.HomeButtonService
adb shell settings put secure accessibility_enabled 1

# 3. Allow immediate scheduling for smoother Home transitions on Fire OS 7
adb shell settings put global alarm_manager_constants min_futurity=0
```

> **Note on unrooted Fire OS 7 Home button behavior:** Amazon Fire OS 7 protects the hardware Home key at the system level on unrooted devices. GlassDeck uses a pre-attached, first-frame-gated cover window to minimize the transition flash when pressing the hardware Home button, and provides **Long-Press Menu (`≡`)** as an instant, **0-flash** Home shortcut from anywhere.

---

## Release Verification

Verify the integrity of the official signed release APK using SHA-256:

| Artifact | SHA-256 |
| :--- | :--- |
| `GlassDeck-v1.0.0.apk` | `5C80B0138F3FE79CA89A544A009617196D77419B04DA2ABC7632062F2953C305` |

```powershell
# PowerShell
Get-FileHash .\GlassDeck-v1.0.0.apk -Algorithm SHA256
```

```bash
# macOS / Linux
sha256sum GlassDeck-v1.0.0.apk
```

---

## Building from Source

Requires **JDK 17** and the **Android SDK** (`compileSdk 35`, `minSdk 26`).

```bash
# Clone the repository
git clone https://github.com/AizenIndex/glassdeck.git
cd glassdeck

# Build a debug APK
./gradlew assembleDebug
```

On Windows PowerShell, use `.\gradlew.bat assembleDebug`. The compiled debug APK will be generated under `app/build/outputs/apk/debug/`.

> **Note:** `keystore.properties` is optional and only required when building a signed release APK (`./gradlew assembleRelease`). Debug builds work out of the box without any signing configuration.

---

## Credits & Licenses

GlassDeck is open-source software released under the **GNU General Public License v3.0 (GPL-3.0)**.

- **Application License:** [`LICENSE`](LICENSE) (GPL-3.0)
- **Bundled Font License:** [`FONT-LICENSE-OFL.txt`](FONT-LICENSE-OFL.txt) (SIL Open Font License 1.1 — Outfit)
- **Third-Party Attributions:** [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md) — credits [`ivantrj/firetv-glass-launcher`](https://github.com/ivantrj/firetv-glass-launcher) (MIT), [`Gathin23/cleanyourtv`](https://github.com/Gathin23/cleanyourtv) (MIT), **AndroidX RecyclerView** (Apache 2.0), **Open-Meteo** (CC BY 4.0), and **GeoNames**.

---

## Support

If GlassDeck makes your Fire TV faster and cleaner, you can support ongoing development here:

<a href="https://buymeacoffee.com/aizenindex">
  <img src="https://img.shields.io/badge/Buy%20Me%20a%20Coffee-aizenindex-FFDD00.svg?style=for-the-badge&amp;logo=buy-me-a-coffee&amp;logoColor=000000" alt="Buy Me a Coffee" />
</a>
